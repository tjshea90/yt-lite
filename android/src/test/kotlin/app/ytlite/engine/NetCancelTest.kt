package app.ytlite.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A request whose coroutine is cancelled ends as a cancellation, not as the IOException("Canceled") OkHttp throws. */
class NetCancelTest {
    @Test fun cancelledGetStaysACancellation() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.start()
        try {
            val job = async(start = CoroutineStart.DEFAULT) { Net.get(server.url("/").toString()) }
            delay(300)
            job.cancel()
            val err = runCatching { job.await() }.exceptionOrNull()
            assertTrue("was $err", err is CancellationException)
        } finally { runCatching { server.shutdown() } }
    }
}
