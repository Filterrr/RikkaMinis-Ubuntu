package com.openminis.app.provider.spoof

import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.provider.MinisUserAgent
import com.openminis.app.provider.anthropic.AnthropicProvider
import com.openminis.app.provider.openai.OpenAIProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Real provider calls, loopback only. No prefs priming, OAuth, or model quota. */
class ClientSpoofProviderTest {
    private lateinit var server: MockWebServer
    private val messages = listOf(LLMMessage(LLMMessage.Role.USER, "hello"))
    private val codex = ClientSpoofSettings(profileId = "codex")
    private val off = ClientSpoofSettings(profileId = "off")
    private val claude = ClientSpoofSettings(profileId = "claude_code")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun openai(
        snapshot: ClientSpoofSettings,
        responses: Boolean = false,
        customUa: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ) = OpenAIProvider(
        apiKey = "test-key",
        model = LLMModel.gpt4oMini,
        basePath = server.url("/v1").toString(),
        extraHeaders = extraHeaders,
        useResponsesAPI = responses,
        customUserAgent = customUa,
        clientSpoofSettings = snapshot,
    )

    private fun anthropic(snapshot: ClientSpoofSettings, customUa: String? = null) =
        AnthropicProvider(
            apiKey = "test-key",
            model = LLMModel.claudeHaiku45,
            // Also guard against accidental /v1/v1/messages routing.
            basePath = server.url("/v1").toString(),
            customUserAgent = customUa,
            clientSpoofSettings = snapshot,
        )

    private fun chatResponse() = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n",
        )

    private fun responsesResponse() = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"ok\"}\n\n" +
                "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[]}}\n\n" +
                "data: [DONE]\n\n",
        )

    private fun anthropicResponse() = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn","usage":{"input_tokens":1,"output_tokens":1}}""")

    private suspend fun takeRequest(): RecordedRequest = withContext(Dispatchers.IO) {
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "Provider never reached MockWebServer" }
    }

    private fun assertHeader(request: RecordedRequest, name: String, value: String) {
        // A correct value alongside a leaked duplicate is still a bug.
        assertEquals(listOf(value), request.headers.values(name))
    }

    private fun assertCodex(request: RecordedRequest) {
        assertHeader(request, "User-Agent", ClientSpoofCatalog.CODEX.userAgent)
        assertHeader(request, "originator", "codex_cli_rs")
        assertNull(request.getHeader("x-app"))
    }

    private fun assertOff(request: RecordedRequest) {
        assertHeader(request, "User-Agent", MinisUserAgent.DEFAULT)
        assertNull(request.getHeader("originator"))
        assertNull(request.getHeader("x-app"))
    }

    private fun assertClaude(request: RecordedRequest) {
        assertHeader(request, "User-Agent", ClientSpoofCatalog.CLAUDE_CODE.userAgent)
        assertHeader(request, "x-app", "cli")
        assertHeader(request, "x-stainless-lang", "js")
        assertNull(request.getHeader("originator"))
    }

    /** Hold A's response until B completes: actual overlap, not a scheduler race. */
    private suspend fun interleave(
        first: suspend () -> LLMResponse,
        second: suspend () -> LLMResponse,
    ): Pair<RecordedRequest, RecordedRequest> = coroutineScope {
        val releaseFirst = CountDownLatch(1)
        val count = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (count.getAndIncrement() == 0 && !releaseFirst.await(10, TimeUnit.SECONDS)) {
                    return MockResponse().setResponseCode(500).setBody("interleave barrier timed out")
                }
                return if (request.path == "/v1/messages") anthropicResponse() else chatResponse()
            }
        }
        withTimeout(15_000) {
            val pendingFirst = async(Dispatchers.IO) { first() }
            try {
                val firstRequest = takeRequest()
                val pendingSecond = async(Dispatchers.IO) { second() }
                val secondRequest = takeRequest()
                assertEquals("ok", pendingSecond.await().text)
                assertFalse("A must still be waiting while B completes", pendingFirst.isCompleted)
                releaseFirst.countDown()
                assertEquals("ok", pendingFirst.await().text)
                firstRequest to secondRequest
            } finally {
                releaseFirst.countDown()
            }
        }
    }

    @Test
    fun `two OpenAI snapshots remain isolated with overlapping calls`() = runBlocking {
        val spoofed = openai(codex)
        val plain = openai(off)
        val (a, b) = interleave(
            { spoofed.sendMessage(messages, null, 64) },
            { plain.sendMessage(messages, null, 64) },
        )
        assertCodex(a)
        assertOff(b)
        assertEquals("/v1/chat/completions", a.path)
        assertEquals(a.path, b.path)
        assertEquals("ok", spoofed.sendMessage(messages, null, 64).text)
        assertCodex(takeRequest())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `OpenAI and Anthropic snapshots stay isolated while responses interleave`() = runBlocking {
        val a = openai(codex)
        val b = anthropic(claude)
        val (openaiRequest, anthropicRequest) = interleave(
            { a.sendMessage(messages, null, 64) },
            { b.sendMessage(messages, null, 64) },
        )
        assertCodex(openaiRequest)
        assertClaude(anthropicRequest)
        assertEquals("/v1/chat/completions", openaiRequest.path)
        assertEquals("/v1/messages", anthropicRequest.path)
        assertEquals("ok", b.sendMessage(messages, null, 64).text)
        assertClaude(takeRequest())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `raw without caller headers inherits Codex snapshot and default auth`() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"ok\":true}"))
        val result = openai(codex).rawPassthroughRequest(null, "POST", emptyMap(), JSONObject().put("test", true))
        assertEquals(200, result.status)
        assertEquals("{\"ok\":true}", String(result.data, Charsets.UTF_8))
        val request = takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("POST", request.method)
        assertCodex(request)
        assertHeader(request, "Authorization", "Bearer test-key")
        assertHeader(request, "Content-Type", "application/json")
        assertTrue(JSONObject(request.body.readUtf8()).getBoolean("test"))
    }

    private suspend fun assertRawCallerLast(headers: Map<String, String>) {
        server.enqueue(MockResponse().setBody("caller reply"))
        val provider = openai(
            codex,
            extraHeaders = mapOf(
                "User-Agent" to "constructor-ua", "originator" to "constructor-origin",
                "Authorization" to "Bearer constructor", "Content-Type" to "application/constructor",
            ),
        )
        // GET avoids OkHttp BridgeInterceptor restoring the request body's media type.
        val result = provider.rawPassthroughRequest("/caller/raw", "GET", headers, null)
        assertEquals(200, result.status)
        val request = takeRequest()
        assertEquals("/caller/raw", request.path)
        assertEquals("GET", request.method)
        assertHeader(request, "User-Agent", "caller-ua")
        assertHeader(request, "originator", "caller-origin")
        assertHeader(request, "Authorization", "Bearer caller")
        assertHeader(request, "Content-Type", "application/caller")
    }

    @Test
    fun `raw lowercase caller headers override spoof auth and content type last`() = runBlocking {
        assertRawCallerLast(mapOf(
            "user-agent" to "caller-ua", "originator" to "caller-origin",
            "authorization" to "Bearer caller", "content-type" to "application/caller",
        ))
    }

    @Test
    fun `raw mixed case caller headers override spoof auth and content type last`() = runBlocking {
        assertRawCallerLast(mapOf(
            "uSeR-aGeNt" to "caller-ua", "OrIgInAtOr" to "caller-origin",
            "aUtHoRiZaTiOn" to "Bearer caller", "cOnTeNt-TyPe" to "application/caller",
        ))
    }

    @Test
    fun `Codex identity does not switch chat completions into responses mode`() = runBlocking {
        server.enqueue(chatResponse())
        assertEquals("ok", openai(codex).sendMessage(messages, null, 64).text)
        val request = takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertCodex(request)
        val body = JSONObject(request.body.readUtf8())
        assertEquals(LLMModel.gpt4oMini.id, body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertTrue(body.has("messages"))
        assertFalse(body.has("input"))
    }

    @Test
    fun `explicit responses mode retains Codex snapshot and responses body`() = runBlocking {
        server.enqueue(responsesResponse())
        assertEquals("ok", openai(codex, responses = true).sendMessage(messages, null, 64).text)
        val request = takeRequest()
        assertEquals("/v1/responses", request.path)
        assertCodex(request)
        val body = JSONObject(request.body.readUtf8())
        assertEquals(LLMModel.gpt4oMini.id, body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertTrue(body.has("input"))
        assertFalse(body.has("messages"))
    }

    @Test
    fun `image generation keeps snapshot and image endpoint even with responses enabled`() = runBlocking {
        // Empty data avoids Android Base64 stubs and any follow-up URL download.
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"data\":[]}"))
        val response = openai(codex, responses = true).generateImage("draw a penguin", n = 1, size = "1024x1024")
        assertEquals("end_turn", response.stopReason)
        assertTrue(response.mediaAttachments.isEmpty())
        val request = takeRequest()
        assertEquals("/v1/images/generations", request.path)
        assertCodex(request)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("draw a penguin", body.getString("prompt"))
        assertEquals(LLMModel.gpt4oMini.id, body.getString("model"))
        assertEquals("1024x1024", body.getString("size"))
        assertFalse(body.has("messages"))
        assertFalse(body.has("input"))
    }

    @Test
    fun `Anthropic off snapshot has default identity without Claude extras`() = runBlocking {
        server.enqueue(anthropicResponse())
        assertEquals("ok", anthropic(off).sendMessage(messages, null, 64).text)
        val request = takeRequest()
        assertEquals("/v1/messages", request.path)
        assertOff(request)
        assertNull(request.getHeader("x-stainless-lang"))
        assertHeader(request, "anthropic-version", "2023-06-01")
        assertHeader(request, "Authorization", "Bearer test-key")
    }

    @Test
    fun `Anthropic ignores incompatible Codex snapshot rather than leaking identity`() = runBlocking {
        server.enqueue(anthropicResponse())
        assertEquals("ok", anthropic(codex).sendMessage(messages, null, 64).text)
        val request = takeRequest()
        assertEquals("/v1/messages", request.path)
        assertOff(request)
        assertNull(request.getHeader("anthropic-beta"))
    }

    @Test
    fun `Anthropic per provider UA wins over Claude snapshot without identity extras`() = runBlocking {
        server.enqueue(anthropicResponse())
        assertEquals("ok", anthropic(claude, customUa = "  explicit-anthropic/1  ").sendMessage(messages, null, 64).text)
        val request = takeRequest()
        assertEquals("/v1/messages", request.path)
        assertHeader(request, "User-Agent", "explicit-anthropic/1")
        assertNull(request.getHeader("x-app"))
        assertNull(request.getHeader("x-stainless-lang"))
        assertNull(request.getHeader("originator"))
    }
}
