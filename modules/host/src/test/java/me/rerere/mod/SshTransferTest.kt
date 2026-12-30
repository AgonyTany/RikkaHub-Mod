package me.rerere.mod

import org.junit.Test
import org.junit.Assert.*
import javax.crypto.AEADBadTagException

class SshTransferTest {
    private val password="not-a-real-secret-42".toCharArray()
    private val binding=ByteArray(32){it.toByte()}
    private val data=mapOf("workspace" to """{"host":"example.invalid","hostKey":{"hash":"host"},"encryptedPassword":"old:sample-password","encryptedPrivateKey":"old:sample-key","encryptedPassphrase":"old:sample-passphrase","jumpHost":{"encryptedPassword":"old:sample-hop","encryptedPrivateKey":"old:sample-hop-key","encryptedPassphrase":"old:sample-hop-pass"}}""")
    private fun seal()=SshTransfer.seal(data,password,binding){it.removePrefix("old:")}
    @Test fun targetAndJumpHost() {
        val box=seal()
        assertFalse(box.decodeToString().contains("sample-"))
        assertFalse(box.contentEquals(seal()))
        val fresh=SshTransfer.reopen(box,password,binding){"new:$it"}
        assertEquals(data.getValue("workspace").replace("old:","new:"),fresh.getValue("workspace"))
    }
    @Test fun failBeforeImport() {
        val box=seal();var count=0
        fun reject(bytes:ByteArray=box,pw:CharArray=password,digest:ByteArray=binding) {
            assertThrows(AEADBadTagException::class.java) { SshTransfer.reopen(bytes,pw,digest){count++;it} }
        }
        reject(pw="incorrect-password".toCharArray());reject(digest=ByteArray(32))
        reject(box.copyOf().apply {this[lastIndex]=(last().toInt() xor 1).toByte()});assertEquals(0,count)
    }
}
