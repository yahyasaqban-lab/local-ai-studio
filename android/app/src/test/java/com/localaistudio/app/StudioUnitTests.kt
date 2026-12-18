package com.localaistudio.app

import com.localaistudio.app.data.BuiltInGrammars
import com.localaistudio.app.data.ChatMessage
import com.localaistudio.app.data.ChatRole
import com.localaistudio.app.data.ChatSession
import com.localaistudio.app.data.DeviceSpecs
import com.localaistudio.app.data.GenerationMetrics
import com.localaistudio.app.data.RamFit
import com.localaistudio.app.data.RunSettings
import com.localaistudio.app.data.SessionExporter
import com.localaistudio.app.data.StructuredOutputMode
import com.localaistudio.app.data.extractQuantizationTag
import com.localaistudio.app.data.formatBytes
import com.localaistudio.app.ui.MarkdownBlock
import com.localaistudio.app.ui.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioUnitTests {

    @Test
    fun extractQuantizationTag_detectsStandardGgufQuants() {
        assertEquals("Q4_K_M", extractQuantizationTag("qwen2.5-1.5b-instruct-q4_k_m.gguf"))
        assertEquals("IQ4_XS", extractQuantizationTag("Llama-3.2-3B-IQ4_XS.gguf"))
        assertEquals("Q8_0", extractQuantizationTag("model-Q8_0.gguf"))
        assertEquals("F16", extractQuantizationTag("gemma-3-1b-f16.gguf"))
    }

    @Test
    fun deviceSpecs_estimateFit_classifiesRamBuckets() {
        val gb = 1024L * 1024L * 1024L
        val phone8Gb = DeviceSpecs(
            totalRamBytes = 8L * gb,
            availableRamBytes = 5L * gb,
            cpuCores = 8,
            freeStorageBytes = 40L * gb
        )
        assertEquals(RamFit.COMFORTABLE, phone8Gb.estimateFit(2L * gb))
        assertEquals(RamFit.TIGHT, phone8Gb.estimateFit(4L * gb))
        assertEquals(RamFit.TOO_LARGE, phone8Gb.estimateFit(6L * gb))
    }

    @Test
    fun runSettings_resolveGrammarGbnf_returnsExpectedGrammar() {
        val off = RunSettings(structuredOutputMode = StructuredOutputMode.NONE)
        assertEquals("", off.resolveGrammarGbnf())

        val jsonMode = RunSettings(structuredOutputMode = StructuredOutputMode.JSON_OBJECT)
        assertEquals(BuiltInGrammars.JSON_OBJECT_GBNF, jsonMode.resolveGrammarGbnf())

        val custom = RunSettings(
            structuredOutputMode = StructuredOutputMode.CUSTOM_GBNF,
            customGrammar = "  root ::= \"ok\"  "
        )
        assertEquals("root ::= \"ok\"", custom.resolveGrammarGbnf())
    }

    @Test
    fun parseMarkdownBlocks_extractsHeadingsParagraphsAndFencedCode() {
        val sample = """
            ## Kotlin Retry Helper

            Use exponential backoff:

            ```kotlin
            suspend fun retry() = Unit
            ```

            - Fast
            - Safe
        """.trimIndent()

        val blocks = parseMarkdownBlocks(sample)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertEquals("Kotlin Retry Helper", (blocks[0] as MarkdownBlock.Heading).text)
        assertTrue(blocks[1] is MarkdownBlock.TextParagraph)
        assertTrue(blocks[2] is MarkdownBlock.CodeBlock)
        val code = blocks[2] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("suspend fun retry() = Unit", code.code)
        assertTrue((blocks[3] as MarkdownBlock.TextParagraph).text.contains("• Fast"))
    }

    @Test
    fun parseMarkdownBlocks_handlesUnclosedStreamingFence() {
        val streaming = "Here is code:\n```python\nprint(1)"
        val blocks = parseMarkdownBlocks(streaming)
        assertEquals(2, blocks.size)
        val code = blocks[1] as MarkdownBlock.CodeBlock
        assertEquals("python", code.language)
        assertEquals("print(1)", code.code)
    }

    @Test
    fun sessionExporter_exportsMarkdownAndJson() {
        val session = ChatSession(
            title = "Test Prompt",
            systemInstruction = "Be concise.",
            messages = listOf(
                ChatMessage(role = ChatRole.USER, content = "Hi"),
                ChatMessage(
                    role = ChatRole.ASSISTANT,
                    content = "Hello!",
                    metrics = GenerationMetrics(10, 20, 100, 1100)
                )
            )
        )
        val md = SessionExporter.toMarkdown(session)
        assertTrue(md.contains("# Test Prompt"))
        assertTrue(md.contains("### User"))
        assertTrue(md.contains("### Model"))

        val json = SessionExporter.toJson(session)
        assertTrue(json.contains("\"title\": \"Test Prompt\""))
        assertTrue(json.contains("\"Hello!\""))
    }

    @Test
    fun formatBytes_formatsReadableUnits() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("1.0 MB", formatBytes(1024L * 1024L))
        assertEquals("2.00 GB", formatBytes(2L * 1024L * 1024L * 1024L))
    }

    @Test
    fun utaBridge_validatesPrivateLanAndEndpoints() {
        assertTrue(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("localhost"))
        assertTrue(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("127.0.0.1"))
        assertTrue(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("192.168.1.42"))
        assertTrue(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("10.0.0.15"))
        assertTrue(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("172.20.5.9"))
        org.junit.Assert.assertFalse(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("8.8.8.8"))
        org.junit.Assert.assertFalse(com.localaistudio.app.uta.isLoopbackOrPrivateLanHost("example.com"))

        val localOnly = com.localaistudio.app.uta.UtaServerStatus(port = 8080, allowLan = false, lanIp = "192.168.1.50")
        assertEquals("http://127.0.0.1:8080/v1", localOnly.preferredEndpointForUta)

        val lanAllowed = com.localaistudio.app.uta.UtaServerStatus(port = 3456, allowLan = true, lanIp = "192.168.1.50")
        assertEquals("http://192.168.1.50:3456/v1", lanAllowed.preferredEndpointForUta)
    }

    @Test
    fun toolCallingHelpers_buildPromptAndExtractOpenAiToolCalls() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val tools = json.parseToJsonElement(
            """[{"type":"function","function":{"name":"read_file","description":"Reads a file","parameters":{"type":"object"}}}]"""
        ) as kotlinx.serialization.json.JsonArray

        val prompt = com.localaistudio.app.uta.buildToolPromptSection(tools)
        assertTrue(prompt.contains("read_file"))
        assertTrue(prompt.contains("Reads a file"))
        assertTrue(prompt.contains("<tool_call>"))

        val raw = "Let me check.\n<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.txt\"}}</tool_call>"
        val (cleaned, calls) = com.localaistudio.app.uta.extractOpenAiToolCalls(raw, json)
        assertEquals("Let me check.", cleaned)
        assertEquals(1, calls.size)
        val first = calls[0] as kotlinx.serialization.json.JsonObject
        val fn = first["function"] as kotlinx.serialization.json.JsonObject
        assertEquals("read_file", (fn["name"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue((fn["arguments"] as kotlinx.serialization.json.JsonPrimitive).content.contains("a.txt"))
    }

    @Test
    fun hayulaHelper_extractsUrlAndTokenFromStartupUrl() {
        val (u1, t1) = com.localaistudio.app.uta.extractHayulaUrlAndToken(
            "http://127.0.0.1:5050/#token=abc123",
            ""
        )
        assertEquals("http://127.0.0.1:5050", u1)
        assertEquals("abc123", t1)

        val (u2, t2) = com.localaistudio.app.uta.extractHayulaUrlAndToken(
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
        val req = com.localaistudio.app.uta.parseHayulaApproval(obj)
        assertEquals("r-42", req.requestId)
        assertEquals("shell", req.kind)
        assertEquals("echo \"مرحبا\" > out.txt\nrm -rf build", req.detail)
        assertEquals(listOf("writes files", "deletes"), req.reasons)
    }

    @Test
    fun parsesHayulaApprovalWithMissingFields() {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement("""{"type":"approval_request","detail":null}""")
            as kotlinx.serialization.json.JsonObject
        val req = com.localaistudio.app.uta.parseHayulaApproval(obj)
        assertEquals("", req.requestId)
        assertEquals("action", req.kind)
        assertEquals("", req.detail)
        assertTrue(req.reasons.isEmpty())
    }

    private class XorCipher : com.localaistudio.app.data.SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun decrypt(blob: ByteArray) = encrypt(blob)
    }

    @Test
    fun secretVaultStoresEncryptedValuesAndRemovesBlank() {
        val dir = kotlin.io.path.createTempDirectory("vault").toFile()
        val file = java.io.File(dir, "secure_secrets.json")
        val vault = com.localaistudio.app.data.SecretVault(file, XorCipher())

        vault.put("hayula_token", "  tok-مرحبا-123  ")
        assertEquals("tok-مرحبا-123", vault.get("hayula_token"))
        assertTrue("plaintext must not be on disk", !file.readText().contains("tok-"))

        // A second instance reads the same file
        assertEquals("tok-مرحبا-123", com.localaistudio.app.data.SecretVault(file, XorCipher()).get("hayula_token"))

        vault.put("hayula_token", "")
        assertEquals("", vault.get("hayula_token"))
        assertEquals("", vault.get("missing"))
        dir.deleteRecursively()
    }

    @Test
    fun secretVaultReturnsEmptyWhenUndecryptable() {
        val dir = kotlin.io.path.createTempDirectory("vault").toFile()
        val file = java.io.File(dir, "secure_secrets.json")
        com.localaistudio.app.data.SecretVault(file, XorCipher()).put("k", "value")
        val broken = object : com.localaistudio.app.data.SecretCipher {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(blob: ByteArray): ByteArray = throw javax.crypto.AEADBadTagException()
        }
        assertEquals("", com.localaistudio.app.data.SecretVault(file, broken).get("k"))
        dir.deleteRecursively()
    }
}
