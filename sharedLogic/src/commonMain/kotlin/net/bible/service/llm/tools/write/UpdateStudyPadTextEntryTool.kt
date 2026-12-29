/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */

package net.bible.service.llm.tools.write

import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import net.bible.service.llm.LlmStrings
import org.koin.mp.KoinPlatform
import net.bible.android.database.IdType
import net.bible.android.database.mydocument.MyDocumentContentType
import net.bible.service.llm.AgentTool
import net.bible.service.llm.AiNoteText
import net.bible.service.llm.ToolCategory
import net.bible.service.llm.agent.AgentContext
import net.bible.service.llm.tools.Tool
import net.bible.service.llm.tools.ToolResult
import net.bible.service.llm.tools.decodeArgs
import net.bible.service.llm.tools.normalizeLlmText
import net.bible.service.llm.tools.shortId
import net.bible.service.llm.tools.typedSuccess
import net.bible.service.llm.tools.yamlToJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import net.bible.service.llm.tools.*

/**
 * Tool for updating the text content of a StudyPad journal text entry.
 */
object UpdateStudyPadTextEntryTool : Tool, KoinComponent {
    private val strings: LlmStrings by inject()
    @Serializable
    data class Args(
        val entryId: IdType = IdType.empty(),
        val text: String = ""
    )

    @Serializable
    data class Result(val entryId: IdType, val textLength: Int)

    override val agentTool = AgentTool.UPDATE_STUDYPAD_TEXT_ENTRY
    override val category = ToolCategory.STUDY_PADS

    override val description = """
        Update the text content of an existing StudyPad journal text entry.
        This replaces the entire text content. Write the text in the entry's own contentType (HTML or MARKDOWN),
        so that it keeps its links and formatting.
    """.trimIndent()

    override val parametersSchema = yamlToJson("""
        type: object
        properties:
          entryId:
            type: string
            description: The ID of the StudyPad text entry to update
          text:
            type: string
            description: The new text content
        required: [entryId, text]
    """)

    override val requiresPermission = true

    private val bookmarkControl get() = KoinPlatform.getKoin().get<net.bible.android.control.bookmark.BookmarkControl>()

    override suspend fun formatActionDescription(arguments: JsonObject): String? {
        val entryId = arguments.optString("entryId", "").takeIf { it.isNotBlank() } ?: return null
        return strings.actionUpdateStudypadTextEntry(shortId(entryId))
    }

    override fun formatArgsForLog(arguments: JsonObject): String? {
        val entryId = arguments.optString("entryId", "").takeIf { it.isNotBlank() } ?: return null
        return shortId(entryId)
    }

    override suspend fun execute(arguments: JsonObject, context: AgentContext): ToolResult {
        val args = try {
            arguments.decodeArgs<Args>()
        } catch (e: Exception) {
            return ToolResult.error("Invalid arguments: ${e.message}", "INVALID_ARGS")
        }
        val text = normalizeLlmText(args.text)

        if (args.entryId.isEmpty) {
            return ToolResult.error("Missing required parameter: entryId")
        }
        if (text.isBlank()) {
            return ToolResult.error("Missing required parameter: text")
        }

        return try {
            val stored = bookmarkControl.getStudyPadById(args.entryId)
                ?: return ToolResult.error("StudyPad text entry not found: ${args.entryId}", "ENTRY_NOT_FOUND")
            val new = AiNoteText.of(text, noteIsMarkup = bookmarkControl.textPageType(stored.contentType) != MyDocumentContentType.MARKDOWN)
            bookmarkControl.updateStudyPadTextEntryText(args.entryId, new.text, new.contentType)

            typedSuccess(Result(
                entryId = args.entryId,
                textLength = new.text.length
            ))
        } catch (e: Exception) {
            ToolResult.error("Failed to update StudyPad text entry: ${e.message}", "UPDATE_ERROR")
        }
    }
}
