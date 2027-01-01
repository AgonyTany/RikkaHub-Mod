package me.rerere.mod

import java.io.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.*
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Outer ZIP contains only authenticated ciphertext. Each archive has a fresh KDF salt.
 * Record index, length and final flag are authenticated. Missing final records must fail. */
object FullBackup {
    const val ENTRY="full/v1.bin"
    private const val SIZE=1024*1024
    private val magic="RikkaHub-Full-1".toByteArray()
    private class StreamKey(password:CharArray,val salt:ByteArray) {
        private val key:SecretKeySpec
        private var sequence=0L
        init {
            require(password.size in 12..1024)
            val spec=PBEKeySpec(password,salt,600000,256)
            val material=try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally {spec.clearPassword()}
            key=try {SecretKeySpec(material,"AES")} finally {material.fill(0)}
        }
        fun record(mode:Int,data:ByteArray,plainSize:Int):ByteArray {
            require(plainSize in 0..SIZE && sequence<0xffffffffL)
            val nonce=ByteBuffer.allocate(12).putInt(1).putLong(sequence++).array()
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode,key,GCMParameterSpec(128,nonce))
            cipher.updateAAD(magic);cipher.updateAAD(salt);cipher.updateAAD(ByteBuffer.allocate(4).putInt(plainSize).array())
            return cipher.doFinal(data,0,if(mode==Cipher.DECRYPT_MODE) plainSize+16 else plainSize)
        }
    }
    fun write(input:InputStream,target:OutputStream,password:CharArray,progress:(Long)->Unit={}) {
        val salt=ByteArray(24).also {SecureRandom().nextBytes(it)}
        val key=StreamKey(password,salt)
        ZipOutputStream(target.buffered()).use { zip ->
            zip.setLevel(0);zip.putNextEntry(ZipEntry(ENTRY))
            val stream=DataOutputStream(zip);stream.write(salt)
            val buffer=ByteArray(SIZE);var total=0L
            try {
                while(true) {
                    val n=input.read(buffer).coerceAtLeast(0)
                    stream.writeInt(n);stream.write(key.record(Cipher.ENCRYPT_MODE,buffer,n))
                    if(n==0) break
                    total+=n;progress(total)
                }
            } finally {buffer.fill(0)}
            zip.closeEntry()
        }
    }
    fun isFull(file:File)=ZipFile(file).use { it.getEntry(ENTRY)!=null }
    fun read(archive:File,target:File,password:CharArray,progress:(Long)->Unit={}) {
        require(target.createNewFile())
        try {
            ZipFile(archive).use { zip ->
                require(zip.size()==1)
                val entry=requireNotNull(zip.getEntry(ENTRY))
                require(entry.size in 44..(archive.length()+65536L))
                val crc=CRC32()
                DataInputStream(CheckedInputStream(zip.getInputStream(entry),crc).buffered()).use { input ->
                    val key=StreamKey(password,ByteArray(24).also { input.readFully(it) })
                    target.outputStream().use { out ->
                        var total=0L
                        var encoded=24L
                        while(true) {
                            val n=input.readInt();require(n in 0..SIZE)
                            val block=ByteArray(n+16);input.readFully(block);encoded+=4L+block.size
                            val data=key.record(Cipher.DECRYPT_MODE,block,n)
                            if(n==0) { require(input.read()==-1 && encoded==entry.size && crc.value==entry.crc);break }
                            try {
                                require(target.parentFile!!.usableSpace>n+16L*1024*1024)
                                out.write(data);total+=n;progress(total)
                            } finally {data.fill(0)}
                        }
                        out.fd.sync()
                    }
                }
            }
        } catch(t:Throwable) {target.delete();throw t}
    }
}
