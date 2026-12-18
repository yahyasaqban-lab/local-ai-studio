package com.localaistudio.agents

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Runs HayulaAgentClient against a fake dashboard on 127.0.0.1. */
class HayulaClientTests {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val client = HayulaAgentClient()
    private var routes: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }

    @Before fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return routes(request)
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private val baseUrl get() = "http://127.0.0.1:${server.port}"
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun probeReadsVersionAndNestedConfigAndSendsBearer() = runBlocking {
        routes = {
            when (it.path) {
                "/api/status" -> json("""{"version":"3.0.1","approval":"ask"}""")
                "/api/config" -> json("""{"config":{"model":{"provider":"ollama","model":"qwen2.5"}}}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val snap = client.probe("$baseUrl/#token=secret-1", "")
        assertTrue(snap.message, snap.reachable)
        assertEquals("3.0.1", snap.version)
        assertEquals("ollama", snap.provider)
        assertEquals("qwen2.5", snap.model)
        assertEquals("ask", snap.approvalPolicy)
        assertTrue(requests.all { it.getHeader("Authorization") == "Bearer secret-1" })
    }

    @Test
    fun probeToleratesOlderConfigShapeWithModelObjectAtRoot() = runBlocking {
        routes = {
            when (it.path) {
                "/api/status" -> json("""{"agent":"configured"}""")
                "/api/config" -> json("""{"model":{"provider":"anthropic"}}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val snap = client.probe(baseUrl, "")
        assertTrue(snap.message, snap.reachable)
        assertEquals("anthropic", snap.provider)
        assertEquals("", snap.model)
    }

    @Test
    fun probeReportsRejectedToken() = runBlocking {
        routes = { MockResponse().setResponseCode(401) }
        val snap = client.probe(baseUrl, "bad")
        assertFalse(snap.reachable)
        assertTrue(snap.message, snap.message.contains("401"))
    }

    @Test
    fun cleartextToPublicHostIsRefusedWithoutAnyRequest() = runBlocking {
        val snap = client.probe("http://8.8.8.8:5050", "tok")
        assertFalse(snap.reachable)
        assertTrue(snap.message, snap.message.contains("https://"))
        assertTrue(client.startRun("http://example.com", "tok", "x", false).isFailure)
    }

    @Test
    fun streamTaskAsChatStreamsTextToolCallsAndApprovals() = runBlocking {
        val ndjson = listOf(
            """{"type":"run_start","task":"hi"}""",
            """{"type":"tool_call","name":"shell","arguments":{"cmd":"ls"}}""",
            """{"type":"approval_request","request_id":"r1","kind":"shell","detail":"rm \"x\""}""",
            """{"type":"approval_decision","request_id":"r1","approved":true}""",
            """{"type":"model_response","text":"مرحبا! Done."}""",
            """{"type":"run_end","agent":"main","status":"done","result":"Done."}""",
            """{"type":"model_response","text":"after end - must be ignored"}""",
        ).joinToString("\n")
        routes = {
            when {
                it.method == "POST" && it.path == "/api/runs" -> json("""{"run_id":"run-7"}""")
                it.path!!.startsWith("/api/runs/run-7/events") -> MockResponse().setBody(ndjson)
                else -> MockResponse().setResponseCode(404)
            }
        }
        var startedId: String? = null
        val approvals = mutableListOf<HayulaApprovalRequest?>()
        val events = client.streamTaskAsChat(
            rawUrl = baseUrl, token = "t", prompt = "hi",
            onRunStarted = { startedId = it }, onApproval = { approvals += it },
        ).toList()

        assertEquals("run-7", startedId)
        val text = events.filterIsInstance<GenerationEvent.Token>().joinToString("") { it.text }
        assertTrue(text, text.contains("shell"))
        assertTrue(text, text.contains("مرحبا! Done."))
        assertFalse(text, text.contains("must be ignored"))
        assertTrue(events.last() is GenerationEvent.Completed)
        assertEquals("rm \"x\"", approvals.first()?.detail)
        assertEquals(null, approvals.last())

        val post = requests.first { it.method == "POST" }
        assertTrue(post.body.readUtf8().contains("\"task\":\"hi\""))
    }

    @Test
    fun streamTaskAsChatFailsCleanlyWhenRunCannotStart() = runBlocking {
        routes = { MockResponse().setResponseCode(500) }
        val events = client.streamTaskAsChat(baseUrl, "t", "hi").toList()
        assertTrue(events.single() is GenerationEvent.Failed)
    }

    @Test
    fun answerApprovalPostsDecision() = runBlocking {
        routes = { MockResponse().setResponseCode(200).setBody("{}") }
        assertTrue(client.answerApproval(baseUrl, "t", "run-7", "r1", true).isSuccess)
        val r = requests.single()
        assertEquals("/api/runs/run-7/approvals/r1", r.path)
        assertTrue(r.body.readUtf8().contains("true"))
    }
}
