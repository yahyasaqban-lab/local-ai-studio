package com.localaistudio.agents

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UtaA2aClientTests {
    @Test
    fun probeReadsAgentCard() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"name":"uta","description":"Uta AI","version":"1.0.0","protocol":"uta-a2a/1","auth":"bearer-token"}""")
        )
        server.start()
        try {
            val client = UtaA2aClient()
            val snap = client.probe(server.url("/").toString())
            assertTrue(snap.reachable)
            assertEquals("uta", snap.name)
            assertEquals("uta-a2a/1", snap.protocol)
            assertEquals("bearer-token", snap.auth)
            assertEquals("/agent.json", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sendTaskPostsBearerTokenAndParsesResult() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"result":"done!","session":"s-123"}""")
        )
        server.start()
        try {
            val client = UtaA2aClient()
            val res = client.sendTask(server.url("/").toString(), "secret-tok", "hello uta", "s-123")
            assertTrue(res.ok)
            assertEquals("done!", res.result)
            assertEquals("s-123", res.session)

            val req = server.takeRequest()
            assertEquals("/a2a/tasks", req.path)
            assertEquals("Bearer secret-tok", req.getHeader("Authorization"))
            assertTrue(req.body.readUtf8().contains("hello uta"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sendTaskReportsAuthFailure() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"detail":"invalid token"}"""))
        server.start()
        try {
            val client = UtaA2aClient()
            val res = client.sendTask(server.url("/").toString(), "bad", "ping")
            assertFalse(res.ok)
            assertTrue(res.error.contains("403"))
            assertTrue(res.error.contains("invalid token"))
        } finally {
            server.shutdown()
        }
    }
}
