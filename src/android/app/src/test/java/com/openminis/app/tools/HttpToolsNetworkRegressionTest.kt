package com.openminis.app.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Local network only; executes the production tools, not copies of their logic. */
class HttpToolsNetworkRegressionTest {
    private fun withServer(test: suspend (MockWebServer) -> Unit) = runBlocking {
        val server = MockWebServer()
        server.start()
        try { test(server) } finally { server.shutdown() }
    }

    private suspend fun call(server: MockWebServer, fetch: Boolean, maxChars: Int = 20000,
                             method: String = "GET"): ToolExecutionResult {
        val args = JSONObject().put("url", server.url("/document"))
            .put("max_chars", maxChars).put("method", method).put("tool_title", "Network regression")
        return if (fetch) WebFetchTool.execute(args.toString()) else HttpRequestTool.execute(args.toString())
    }

    private fun assertBodyDisconnectFails(fetch: Boolean) = withServer { server ->
        server.enqueue(MockResponse().setBody("DOCUMENT".repeat(2000))
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val result = call(server, fetch)
        assertFalse("fetch=$fetch: ${result.output}", result.success)
        assertTrue(result.output.startsWith("Error:"))
        assertEquals("Network regression", result.toolTitle)
    }

    @Test fun bodyDisconnectFailsHttpRequest() = assertBodyDisconnectFails(false)
    @Test fun bodyDisconnectFailsWebFetch() = assertBodyDisconnectFails(true)

    @Test fun exactRawBudgetIsNotMarkedTruncated() = withServer { server ->
        val rawBudget = 2 * 1024 * 1024
        val prefix = "<p>VISIBLE</p><!--"
        val suffix = "-->"
        for (extraByte in listOf(false, true)) {
            val body = prefix + "x".repeat(rawBudget - prefix.length - suffix.length) + suffix +
                if (extraByte) " " else ""
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body))
            val result = call(server, true, maxChars = 100)
            assertTrue(result.output, result.success)
            assertEquals(result.output, extraByte, result.output.contains("TRUNCATED"))
            assertEquals("VISIBLE", result.output.substringAfter('\n'))
        }
    }

    @Test fun htmlScannerHandlesQuotedTagsAndUnclosedComments() = withServer { server ->
        val html = "<SCRIPT data-value='>'>SECRET</script-extra>SECRET</ScRiPt>" +
            "<p>VISIBLE</p><!-- SECRET<title>BAD</title>"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(html))
        val result = call(server, true)
        assertTrue(result.output, result.success)
        assertEquals("VISIBLE", result.output.substringAfter('\n'))
    }

    @Test fun legitimateEmptyResponsesSucceed() = withServer { server ->
        for (fetch in listOf(false, true)) {
            for (status in listOf(200, 204)) {
                server.enqueue(MockResponse().setResponseCode(status).setBody(""))
                val result = call(server, fetch)
                assertTrue("fetch=$fetch status=$status: ${result.output}", result.success)
                assertEquals("", result.output.substringAfter('\n'))
                assertFalse(result.output.contains("TRUNCATED"))
            }
        }
        server.enqueue(MockResponse().setHeader("Content-Length", "12345"))
        val head = call(server, false, method = "HEAD")
        assertTrue(head.output, head.success)
        assertEquals("", head.output.substringAfter('\n'))
    }

    @Test fun skipsLargeInlineBlocksBeforeReadableArticle() = withServer { server ->
        // End tags are past the old max_chars*4+4096 cap, but inside the independent HTML budget.
        for (tag in listOf("script", "style", "noscript", "template")) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<$tag>" + "INLINE_SECRET ".repeat(10000) + "</$tag><p>ARTICLE_TEXT</p>"))
            val result = call(server, true, maxChars = 100)
            assertTrue(result.output, result.success)
            assertTrue("tag=$tag: ${result.output}", result.output.contains("ARTICLE_TEXT"))
            assertFalse(result.output.contains("INLINE_SECRET"))
        }
    }

    @Test fun dropsHiddenTailBeyondHardRawBudget() = withServer { server ->
        for (opener in listOf("<script>", "<style>", "<noscript>", "<template>", "<!--")) {
            val closer = if (opener == "<!--") "-->" else opener.replace("<", "</")
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<p>VISIBLE</p>" + opener + "SECRET".repeat(800000) + closer + "<p>AFTER</p>"))
            val result = call(server, true, maxChars = 100)
            assertTrue(result.output, result.success)
            assertTrue(result.output.contains("VISIBLE"))
            assertFalse("$opener: ${result.output}", result.output.contains("SECRET"))
            assertFalse(result.output.contains("AFTER"))
            assertTrue("$opener: ${result.output}", result.output.contains("TRUNCATED"))
        }
    }

    @Test fun completeHtmlStillExtractsTitleEntitiesAndParagraphs() = withServer { server ->
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
            .setBody("<!-- <title>WRONG</title> --><script><title>WRONG</title></script>" +
                "<html><head><title>News &amp; Notes</title><style>SECRET</style></head>" +
                "<body><p>Hello <b>world</b> &amp; friends</p><p>第二段</p>" +
                "<template><template>SECRET</template>SECRET</template></body></html>"))
        val result = call(server, true)
        assertTrue(result.output, result.success)
        assertTrue(result.output.contains("[News & Notes]"))
        assertTrue(result.output.contains("Hello world & friends"))
        assertTrue(result.output.contains("第二段"))
        assertFalse(result.output.contains("SECRET"))
        assertFalse(result.output.contains("WRONG"))
        assertFalse(result.output.contains("TRUNCATED"))
    }

    @Test fun utf8RawTruncationUsesBytesNotDecodedCharacters() = withServer { server ->
        // Hidden multibyte data reaches the raw cap while the extracted text stays below max_chars.
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8")
            .setBody("<p>VISIBLE</p><script>" + "中".repeat(1500000) + "</script>"))
        val result = call(server, true, maxChars = 100)
        assertTrue(result.output, result.success)
        assertTrue(result.output.contains("TRUNCATED"))
        assertFalse(result.output.substringAfter('\n').contains("中"))
        assertTrue(result.output.contains("VISIBLE"))
    }

    @Test fun reportsActualUtf8ByteCountAndNoFalseTruncation() = withServer { server ->
        val body = "<p>中文</p>"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body))
        val result = call(server, true, maxChars = 100)
        assertTrue(result.output, result.success)
        assertTrue(result.output, result.output.contains("${body.toByteArray(Charsets.UTF_8).size} bytes"))
        assertFalse(result.output.contains("TRUNCATED"))
    }

    @Test fun exposesOnlyBoundedAllowlistedHeaders() = withServer { server ->
        server.enqueue(MockResponse().setHeader("ETag", "test-etag")
            .setHeader("Retry-After", "75").setHeader("Location", "/next")
            .setHeader("Content-Length", "12345").setHeader("Set-Cookie", "SECRET_COOKIE")
            .setHeader("X-Private", "SECRET_PRIVATE"))
        val result = call(server, false, method = "HEAD")
        assertTrue(result.output, result.success)
        for (header in listOf("ETag: test-etag", "Retry-After: 75", "Location: /next", "Content-Length: 12345")) {
            assertTrue(result.output, result.output.contains(header))
        }
        assertFalse(result.output.contains("SECRET"))
        server.enqueue(MockResponse().setHeader("ETag", "x".repeat(20000)).setBody("OK"))
        val bounded = call(server, false)
        assertTrue(bounded.output, bounded.success)
        assertTrue("header output length=${bounded.output.length}", bounded.output.length < 3000)
        assertTrue(bounded.output.endsWith("OK"))
    }

    @Test fun cancellationIsNotReturnedAsToolFailure() = withServer { server ->
        for (fetch in listOf(false, true)) {
            val job = Job()
            job.cancel()
            try {
                withContext(job) { call(server, fetch) }
                fail("cancelled tool must throw")
            } catch (_: CancellationException) {
                // Cancellation belongs to the caller, never an empty successful result.
            }
        }
    }
}
