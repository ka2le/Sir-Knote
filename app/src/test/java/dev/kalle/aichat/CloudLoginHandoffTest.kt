package dev.kalle.aichat

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
import java.net.URI

class CloudLoginHandoffTest {
    private suspend fun request(handoff: CloudLoginHandoff,target: String): String=withContext(Dispatchers.IO) {
        Socket("127.0.0.1",URI(handoff.redirect).port).use {
            it.soTimeout=3000
            it.getOutputStream().write("GET $target HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
            it.getInputStream().bufferedReader().readText()
        }
    }
    @Test fun validCallbackWaitsForAppReturnAndNeverLeaksCredentialsIntoPage() = runBlocking {
        withTimeout(8000) {
            CloudLoginHandoff().use { handoff ->
                val foreground=MutableStateFlow(false);val received=CompletableDeferred<Unit>()
                val result=async { handoff.awaitReturn("secret-state",null,foreground) { received.complete(Unit) } }
                val html=request(handoff,"/auth/callback?code=secret-code&state=secret-state&client_id=issued")
                received.await();assertFalse(result.isCompleted)
                assertTrue(html.startsWith("HTTP/1.1 200"));assertTrue(html.contains("Return to app"))
                assertTrue(html.contains("package=dev.kalle.aichat"));assertTrue(html.contains("no-store"))
                assertFalse(html.contains("secret-code"));assertFalse(html.contains("secret-state"))
                foreground.value=true
                assertEquals("secret-code" to "issued",result.await())
            }
        }
    }
    @Test fun speculativeConnectionsAndWrongStateDoNotTerminatePendingLogin() = runBlocking {
        withTimeout(8000) {
            CloudLoginHandoff().use { handoff ->
                val result=async { handoff.awaitReturn("state","issued",MutableStateFlow(true)) {} }
                withContext(Dispatchers.IO) { Socket("127.0.0.1",URI(handoff.redirect).port).close() }
                assertTrue(request(handoff,"/auth/callback?error=access_denied&state=not-state").startsWith("HTTP/1.1 400"))
                assertFalse(result.isCompleted)
                request(handoff,"/auth/callback?code=code&state=state")
                assertEquals("code" to "issued",result.await())
            }
        }
    }
    @Test fun cancelAfterCallbackNeverContinuesWhenForegroundReturns() = runBlocking {
        withTimeout(8000) {
            CloudLoginHandoff().use { handoff ->
                val foreground=MutableStateFlow(false);val received=CompletableDeferred<Unit>();var exchanged=false
                val result=launch { handoff.awaitReturn("state","issued",foreground) { received.complete(Unit) };exchanged=true }
                request(handoff,"/auth/callback?code=code&state=state")
                received.await();result.cancelAndJoin();foreground.value=true;yield()
                assertFalse(exchanged)
            }
        }
    }
}
