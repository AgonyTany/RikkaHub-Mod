package me.rerere.mod

import kotlinx.serialization.json.*
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable SSH records: transform only credential fields, never persist their clear values. */
object SshTransfer {
    private const val LIMIT=4*1024*1024
    private val version="RikkaHub-SSH-v1".toByteArray()
    private val fields=setOf("encryptedPassword","encryptedPrivateKey","encryptedPassphrase")
    private fun transform(config:JsonObject,convert:(String)->String,top:Boolean=true):JsonObject = buildJsonObject {
        config.forEach { (k,v) ->
            put(k,when {
                v==JsonNull -> v
                k in fields -> JsonPrimitive(convert(v.jsonPrimitive.content))
                top && k=="jumpHost" -> transform(v.jsonObject,convert,false)
                else -> v
            })
        }
    }
    private fun cipher(mode:Int,password:CharArray,header:ByteArray,binding:ByteArray):Cipher {
        require(password.size in 12..1024 && binding.size==32)
        val spec=PBEKeySpec(password,header.copyOfRange(0,16),600000,256)
        val key=try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally {spec.clearPassword()}
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode,SecretKeySpec(key,"AES"),GCMParameterSpec(128,header,16,12))
                updateAAD(version);updateAAD(header);updateAAD(binding)
            }
        } finally {key.fill(0)}
    }
    fun seal(rows:Map<String,String>,password:CharArray,binding:ByteArray,unsealLocal:(String)->String):ByteArray {
        require(rows.isNotEmpty() && rows.size<=1024)
        val header=ByteArray(28).also { SecureRandom().nextBytes(it) }
        val box=cipher(Cipher.ENCRYPT_MODE,password,header,binding)
        val clear=buildJsonObject {
            rows.forEach { (id,value) -> put(id,transform(Json.parseToJsonElement(value).jsonObject,unsealLocal)) }
        }.toString().toByteArray()
        return try { require(clear.size<=LIMIT);header+box.doFinal(clear) } finally {clear.fill(0)}
    }
    fun reopen(envelope:ByteArray,password:CharArray,binding:ByteArray,sealLocal:(String)->String):Map<String,String> {
        require(envelope.size in 44..(LIMIT+44))
        val clear=cipher(Cipher.DECRYPT_MODE,password,envelope.copyOfRange(0,28),binding).doFinal(envelope,28,envelope.size-28)
        return try {
            val rows=Json.parseToJsonElement(clear.decodeToString(throwOnInvalidSequence=true)).jsonObject
            require(rows.size in 1..1024)
            rows.mapValues { (_,config)-> transform(config.jsonObject,sealLocal).toString() }
        } finally {clear.fill(0)}
    }
}
