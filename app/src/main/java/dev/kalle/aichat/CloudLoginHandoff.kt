package dev.kalle.aichat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** The browser returns only a code. No OpenAI network call runs until the app returns. */
class CloudLoginHandoff: Closeable {
    private val listener=ServerSocket(0,4,InetAddress.getByName("127.0.0.1")).apply { soTimeout=250 }
    val redirect="http://127.0.0.1:${listener.localPort}/auth/callback"

    suspend fun awaitReturn(state: String,client: String?,foreground: StateFlow<Boolean>,received: ()->Unit): Pair<String,String> {
        val callback=receive(state,client)
        received()
        foreground.first { it }
        currentCoroutineContext().ensureActive()
        return callback
    }

    private suspend fun receive(state: String,client: String?): Pair<String,String> = withContext(Dispatchers.IO) {
        while(true) {
            currentCoroutineContext().ensureActive()
            val connection=try { listener.accept() } catch(_: SocketTimeoutException) { continue }
            var result: Pair<String,String>?=null
            var declined: CloudAuthorizationDeclined?=null
            connection.use { socket ->
                socket.soTimeout=1500
                val valid=runCatching {
                    val source=socket.getInputStream().source().buffer()
                    val first=source.readUtf8LineStrict(16384).split(' ')
                    var bytes=0
                    while(true) { val line=source.readUtf8LineStrict(16384); bytes+=line.length; require(bytes<32768); if(line.isEmpty()) break }
                    require(first.firstOrNull()=="GET") { "Invalid callback method" }
                    CloudProtocol.callback(first.getOrNull(1).orEmpty(),state,client)
                }
                result=valid.getOrNull()
                declined=valid.exceptionOrNull() as? CloudAuthorizationDeclined
                val page=CloudProtocol.callbackPage(valid.isSuccess).toByteArray(Charsets.UTF_8)
                try {
                    socket.getOutputStream().write(("HTTP/1.1 ${if(valid.isSuccess) "200 OK" else "400 Bad Request"}\r\n"+
                        "Content-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n"+
                        "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'\r\n"+
                        "Connection: close\r\nContent-Length: ${page.size}\r\n\r\n").toByteArray()+page)
                } catch(_: IOException) { /* A closed browser socket does not invalidate a validated callback. */ }
            }
            declined?.let { throw it }
            result?.let { return@withContext it }
            // Empty speculative connections, malformed HTTP and unrelated requests do not end login.
        }
        @Suppress("UNREACHABLE_CODE") error("Callback listener closed")
    }
    override fun close() { listener.close() }
}
