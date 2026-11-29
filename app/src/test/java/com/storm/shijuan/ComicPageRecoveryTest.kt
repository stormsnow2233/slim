package com.storm.shijuan

import coil.network.HttpException
import com.storm.shijuan.ui.ComicPageRecovery
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class ComicPageRecoveryTest {
    private fun failure(status: Int, after: String? = null): Throwable {
        val response = Response.Builder().request(Request.Builder().url("https://example.org/page").build())
            .protocol(Protocol.HTTP_1_1).code(status).message("fixture")
        if (after != null) response.header("Retry-After", after)
        return HttpException(response.build())
    }

    @Test fun transientFailuresRetryWithBoundedDelay() {
        assertEquals(400L, ComicPageRecovery.retryDelay(failure(502)))
        assertEquals(400L, ComicPageRecovery.retryDelay(SocketTimeoutException()))
        assertEquals(2000L, ComicPageRecovery.retryDelay(failure(429, "2")))
    }

    @Test fun permanentFailuresAndLongServerBackoffsDoNotRetry() {
        assertNull(ComicPageRecovery.retryDelay(failure(404)))
        assertNull(ComicPageRecovery.retryDelay(failure(403)))
        assertNull(ComicPageRecovery.retryDelay(failure(503, "90")))
        assertNull(ComicPageRecovery.retryDelay(SSLHandshakeException("fixture")))
    }
}
