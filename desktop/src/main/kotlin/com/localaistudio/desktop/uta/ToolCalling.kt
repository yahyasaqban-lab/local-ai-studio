package com.localaistudio.desktop.uta

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

private val TOOL_CALL_REGEX = Regex("<tool_call>\\s*(.*?)\\s*</tool_call>", RegexOption.DOT_MATCHES_ALL)

/** Describes OpenAI-style `tools` to a plain GGUF model using `<tool_call>` text instructions. */
internal fun buildToolPromptSection(tools: JsonArray): String {
    val sb = StringBuilder()
    sb.append("You can call tools. Available tools:\n")
    for (t in tools) {
        val fn = runCatching {
            val o = t.jsonObject
            o["function"]?.jsonObject ?: o
        }.getOrNull() ?: continue
        val name = fn["name"]?.jsonPrimitive?.content ?: continue
        val desc = fn["description"]?.jsonPrimitive?.content.orEmpty()
        val params = fn["parameters"]?.toString().orEmpty()
        sb.append("- ").append(name)
        if (desc.isNotBlank()) sb.append(": ").append(desc)
        if (params.isNotBlank()) sb.append("\n  parameters (JSON schema): ").append(params)
        sb.append('\n')
    }
    sb.append(
        "\nTo call a tool, reply with exactly one or more blocks of the form:\n" +
            "<tool_call>{\"name\": \"TOOL_NAME\", \"arguments\": {...}}</tool_call>\n" +
            "and nothing else after them. If no tool is needed, answer normally.",
    )
    return sb.toString()
}

/** Parses `<tool_call>` blocks out of model output into OpenAI `tool_calls`. Returns (cleanText, calls). */
internal fun extractOpenAiToolCalls(raw: String, json: Json): Pair<String, JsonArray> {
    val calls = mutableListOf<JsonObject>()
    for (m in TOOL_CALL_REGEX.findAll(raw)) {
        val obj = runCatching { json.parseToJsonElement(m.groupValues[1]).jsonObject }.getOrNull() ?: continue
        val name = obj["name"]?.jsonPrimitive?.content ?: continue
        val args = obj["arguments"] ?: obj["parameters"] ?: JsonObject(emptyMap())
        val argsStr = if (args is JsonPrimitive && args.isString) args.content else args.toString()
        calls += buildJsonObject {
            put("id", "call_" + UUID.randomUUID().toString().replace("-", "").take(24))
            put("type", "function")
            put("function", buildJsonObject {
                put("name", name)
                put("arguments", argsStr)
            })
        }
    }
    if (calls.isEmpty()) return raw to JsonArray(emptyList())
    val cleaned = TOOL_CALL_REGEX.replace(raw, "").trim()
    return cleaned to buildJsonArray { calls.forEach { add(it) } }
}
