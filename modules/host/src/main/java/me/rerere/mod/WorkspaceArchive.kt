package me.rerere.mod

import java.io.*
import java.nio.file.*
import java.nio.file.attribute.*
import java.util.zip.*
import kotlinx.coroutines.*

/** Walk app-owned directories without following links. Never walk a mounted Android path. */
object WorkspaceArchive {
    private const val PREFIX="local-v1/"
    private val rootId=Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")
    private val excluded=setOf("proc","sys","dev","storage","workspace","skills","builtin_skills","tool_outputs","upload","tmp","run")
    private const val RESERVE=32L*1024*1024
    private fun validate(rel:String) {
        val parts=rel.split('/')
        require(rel.length<=4096 && parts.size in 2..256 && rootId.matches(parts.first()))
        require(parts[1] in setOf("linux","files"))
        require(parts.none { it.isEmpty() || it=="." || it==".." || '\u0000' in it || '\\' in it })
        if(parts[1]=="linux" && parts.size>2) require(parts[2] !in excluded)
    }
    private fun linkDestination(rel:String,link:String):Path {
        // Apply the same link policy before writing AND before restoring a link.
        // Interpret relative targets in archive-space, not against a live filesystem.
        require(rel.count { it=='/' }>=2 && link.toByteArray().size in 1..4096)
        val destination=Paths.get(link)
        val area=Paths.get(rel.substringBefore('/')+ "/" + rel.split('/')[1])
        val parent=Paths.get(rel).parent
        if(!destination.isAbsolute) require(parent.resolve(destination).normalize().startsWith(area))
        else if(rel.split('/')[1]=="linux") {
            require(!destination.normalize().startsWith(Paths.get("/data")))
        } else require(destination.normalize().startsWith(Paths.get("/workspace")))
        return destination
    }
    private fun mode(path:Path)=Files.getPosixFilePermissions(path,LinkOption.NOFOLLOW_LINKS).fold(0) { bits,flag -> bits or (1 shl (8-flag.ordinal)) }
    private fun restoreMode(p:Path,bits:Int) {
        val set=PosixFilePermission.values().filter { bits and (1 shl (8-it.ordinal)) != 0 }.toSet()
        Files.setPosixFilePermissions(p,set)
    }
    private suspend fun copy(input:InputStream,out:OutputStream,expected:Long,progress:(Long)->Unit) {
        val buf=ByteArray(65536);var count=0L
        while(true) {
            currentCoroutineContext().ensureActive()
            val n=input.read(buf);if(n<0) break
            count+=n;require(count<=expected);out.write(buf,0,n);progress(n.toLong())
        }
        check(count==expected) { "File changed while backing up" }
    }
    private fun paths(start:Path,linux:Boolean): Sequence<Path> = sequence {
        val queue=java.util.ArrayDeque<Path>();queue.add(start)
        while(queue.isNotEmpty()) {
            val p=queue.removeLast();yield(p)
            if(Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)) Files.newDirectoryStream(p).use { stream ->
                for (child in stream) {
                    if(linux && p==start && child.fileName.toString() in excluded) continue
                    require(queue.size<500000);queue.add(child)
                }
            }
        }
    }
    suspend fun export(base:File,ids:Set<String>,zip:ZipOutputStream,progress:(Long)->Unit={}) {
        var count=0;var total=0L
        zip.putNextEntry(ZipEntry("local-v1/format"));zip.write(1);zip.closeEntry()
        for (id in ids.sorted()) {
            require(rootId.matches(id))
            val root=File(base,id)
            require(root.canonicalFile==File(base.canonicalFile,id))
            for (area in listOf("files","linux")) {
                val start=File(root,area).toPath()
                if(Files.notExists(start,LinkOption.NOFOLLOW_LINKS)) continue
                require(Files.isDirectory(start,LinkOption.NOFOLLOW_LINKS))
                run {
                    for(path in paths(start,area=="linux")) {
                        currentCoroutineContext().ensureActive()
                        val part=start.relativize(path).toString()
                        if(area=="linux" && part.substringBefore('/') in excluded) continue
                        val rel="$id/$area"+if(part.isEmpty()) "" else "/$part"
                        validate(rel);require(++count<=500000)
                        val info=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
                        val kind=when {info.isSymbolicLink->"l";info.isDirectory->"d";info.isRegularFile->"f";else->continue}
                        val bits=if(kind=="l") 0 else mode(path)
                        val link=if(kind=="l") Files.readSymbolicLink(path).toString().also { linkDestination(rel,it) } else null
                        zip.putNextEntry(ZipEntry("$PREFIX$kind/$bits/$rel").apply { time=info.lastModifiedTime().toMillis() })
                        if(link!=null) zip.write(link.toByteArray())
                        if(kind=="f") {
                            Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS).use { input ->
                                copy(input,zip,info.size()) {total+=it;progress(total)}
                            }
                            check(Files.getLastModifiedTime(path,LinkOption.NOFOLLOW_LINKS)==info.lastModifiedTime())
                        }
                        zip.closeEntry()
                    }
                }
            }
        }
    }
    suspend fun stage(zip:ZipFile,target:File,progress:(Long)->Unit={}) {
        require(!target.exists() && target.mkdirs())
        val entries=zip.entries().asSequence().filter { it.name.startsWith(PREFIX) }.take(500002).toList()
        require(entries.size<=500001)
        val format=entries.single { it.name==PREFIX+"format" }
        require(BackupCopy.readEntry(zip,format,1).contentEquals(byteArrayOf(1)))
        val seen=hashSetOf<String>();val links=mutableListOf<Pair<Path,Path>>()
        val directories=mutableListOf<Pair<Path,Int>>()
        var total=0L
        for(entry in entries) {
            if(entry.name==format.name) continue
            currentCoroutineContext().ensureActive()
            val (kind,mode,rel)=entry.name.removePrefix(PREFIX).split('/',limit=3)
            validate(rel);require(seen.add(rel))
            val bits=mode.toInt();require(bits in 0..511)
            val path=target.toPath().resolve(rel)
            require(entry.size>=0 && entry.size<target.usableSpace-RESERVE)
            Files.createDirectories(path.parent)
            when(kind) {
                "l" -> {
                    require(rel.count { it=='/' }>=2 && entry.size in 1..4096)
                    val link=BackupCopy.readEntry(zip,entry,4096).decodeToString(throwOnInvalidSequence=true)
                    val destination=linkDestination(rel,link)
                    links.add(path to destination)
                }
                "d" -> { require(BackupCopy.readEntry(zip,entry,0).isEmpty());Files.createDirectories(path);directories.add(path to bits) }
                "f" -> {
                    require(rel.count { it=='/' }>=2)
                    Files.newOutputStream(path,StandardOpenOption.CREATE_NEW).use { out ->
                        val checksum=CRC32()
                        CheckedInputStream(zip.getInputStream(entry),checksum).use { input ->
                            copy(input,out,entry.size) {total+=it;progress(total)}
                        }
                        require(checksum.value==entry.crc) { "Backup entry integrity check failed" }
                    }
                    if(entry.time>=0) Files.setLastModifiedTime(path,FileTime.fromMillis(entry.time))
                    restoreMode(path,bits)
                }
                else -> error("Unknown entry kind")
            }
        }
        // Never follow a link while extracting an archive. All links are created last.
        links.forEach { (path,_) -> require(Files.notExists(path,LinkOption.NOFOLLOW_LINKS)) }
        links.forEach { (path,dest) -> Files.createSymbolicLink(path,dest) }
        directories.asReversed().forEach { (path,bits) -> restoreMode(path,bits) }
    }
    fun discard(file:File) {
        if(Files.notExists(file.toPath(),LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(file.toPath(),object:SimpleFileVisitor<Path>() {
            override fun visitFile(path:Path,attrs:BasicFileAttributes):FileVisitResult {Files.delete(path);return FileVisitResult.CONTINUE}
            override fun postVisitDirectory(dir:Path,exc:IOException?):FileVisitResult {if(exc!=null) throw exc;Files.delete(dir);return FileVisitResult.CONTINUE}
        })
    }
}
