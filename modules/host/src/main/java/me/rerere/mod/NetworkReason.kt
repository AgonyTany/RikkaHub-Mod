package me.rerere.mod

import android.content.Context
import java.io.EOFException
import java.net.ProtocolException
import java.net.SocketException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/** No URL, body, request headers or exception message is rendered or retained. */
object NetworkReason {
    internal fun resource(error:Throwable):Int {
        val chain=generateSequence(error) { it.cause }.take(10).toList()
        return when {
            chain.any {it is SSLHandshakeException} -> R.string.mod_net_handshake
            chain.any {it is SSLException} -> R.string.mod_net_tls
            chain.any {it is EOFException || it.message?.contains("unexpected end of stream",true)==true} -> R.string.mod_net_eof
            chain.any {it is SocketException && it.message?.contains("reset",true)==true} -> R.string.mod_net_reset
            chain.any {it is ProtocolException || it.javaClass.simpleName=="StreamResetException"} -> R.string.mod_net_http
            chain.any {it is SocketException} -> R.string.mod_net_socket
            else -> R.string.mod_net_other
        }
    }
    fun describe(context:Context,error:Throwable):String = context.getString(resource(error))
}
