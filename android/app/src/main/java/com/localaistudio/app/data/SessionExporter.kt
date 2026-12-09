package com.localaistudio.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object SessionExporter {

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun toMarkdown(session: ChatSession): String = buildString {
        appendLine("# ${session.title}")
        appendLine()
        if (session.systemInstruction.isNotBlank()) {
            appendLine("## System Instructions")
            appendLine()
            appendLine(session.systemInstruction.trim())
            appendLine()
        }
        appendLine("## Conversation")
        appendLine()
        session.messages.forEach { msg ->
            val heading = when (msg.role) {
                ChatRole.USER -> "### User"
                ChatRole.ASSISTANT -> "### Model"
                ChatRole.SYSTEM -> "### System"
            }
            appendLine(heading)
            appendLine()
            appendLine(msg.content)
            appendLine()
        }
    }.trim()

    fun toJson(session: ChatSession): String = prettyJson.encodeToString(session)
}
