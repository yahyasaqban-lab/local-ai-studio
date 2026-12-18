package com.localaistudio.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentsTests {
    @Test
    fun hostChecks_allowOnlyLoopbackAndPrivateLan() {
        assertTrue(isLoopbackOrPrivateLanHost("localhost"))
        assertTrue(isLoopbackOrPrivateLanHost("127.0.0.1"))
        assertTrue(isLoopbackOrPrivateLanHost("192.168.1.42"))
        assertTrue(isLoopbackOrPrivateLanHost("10.0.0.15"))
        assertTrue(isLoopbackOrPrivateLanHost("172.20.5.9"))
        assertFalse(isLoopbackOrPrivateLanHost("8.8.8.8"))
        assertFalse(isLoopbackOrPrivateLanHost("example.com"))
    }

    @Test
    fun toolCallingHelpers_buildPromptAndExtractOpenAiToolCalls() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val tools = json.parseToJsonElement(
            """[{"type":"function","function":{"name":"read_file","description":"Reads a file","parameters":{"type":"object"}}}]"""
        ) as kotlinx.serialization.json.JsonArray

        val prompt = buildToolPromptSection(tools)
        assertTrue(prompt.contains("read_file"))
        assertTrue(prompt.contains("Reads a file"))
        assertTrue(prompt.contains("<tool_call>"))

        val raw = "Let me check.\n<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.txt\"}}</tool_call>"
        val (cleaned, calls) = extractOpenAiToolCalls(raw, json)
        assertEquals("Let me check.", cleaned)
        assertEquals(1, calls.size)
        val first = calls[0] as kotlinx.serialization.json.JsonObject
        val fn = first["function"] as kotlinx.serialization.json.JsonObject
        assertEquals("read_file", (fn["name"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue((fn["arguments"] as kotlinx.serialization.json.JsonPrimitive).content.contains("a.txt"))
    }

    @Test
    fun hayulaHelper_extractsUrlAndTokenFromStartupUrl() {
        val (u1, t1) = extractHayulaUrlAndToken(
            "http://127.0.0.1:5050/#token=abc123",
            ""
        )
        assertEquals("http://127.0.0.1:5050", u1)
        assertEquals("abc123", t1)

        val (u2, t2) = extractHayulaUrlAndToken(
            "http://192.168.1.25:5050/",
            "http://192.168.1.25:5050/#token=xyz789&foo=1"
        )
        assertEquals("http://192.168.1.25:5050/", u2)
        assertEquals("http://192.168.1.25:5050/#token=xyz789&foo=1".substringAfter("#token=").substringBefore("&"), t2)
    }

    @Test
    fun parsesHayulaApprovalWithQuotesAndArabic() {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"type":"approval_request","request_id":"r-42","kind":"shell",""" +
                """"detail":"echo \"مرحبا\" > out.txt\nrm -rf build","reasons":["writes files","deletes"]}"""
        ).let { it as kotlinx.serialization.json.JsonObject }
        val req = parseHayulaApproval(obj)
        assertEquals("r-42", req.requestId)
        assertEquals("shell", req.kind)
        assertEquals("echo \"مرحبا\" > out.txt\nrm -rf build", req.detail)
        assertEquals(listOf("writes files", "deletes"), req.reasons)
    }

    @Test
    fun parsesHayulaApprovalWithMissingFields() {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement("""{"type":"approval_request","detail":null}""")
            as kotlinx.serialization.json.JsonObject
        val req = parseHayulaApproval(obj)
        assertEquals("", req.requestId)
        assertEquals("action", req.kind)
        assertEquals("", req.detail)
        assertTrue(req.reasons.isEmpty())
    }
}
