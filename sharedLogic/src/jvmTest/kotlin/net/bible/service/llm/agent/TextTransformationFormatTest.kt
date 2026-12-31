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

package net.bible.service.llm.agent

import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.bible.android.database.IdType
import net.bible.service.llm.AgentPrompt
import net.bible.service.llm.AiSettings
import net.bible.service.llm.LlmStrings
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/** #4422: a text transformation is asked for in one format, that of the note. */
class TextTransformationFormatTest {
    private val rawPrompt = File("../app/src/main/res/raw/llm_text_transformation_system_prompt.md").readText()

    @AfterTest fun tearDown() = stopKoin()

    private inline fun <reified T> stub(values: Map<String, String?>): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            check(m.name in values) { "Unexpected call: ${m.name}" }
            values[m.name]
        } as T

    private fun systemPrompt(noteType: String?, customPrompt: String? = null): String {
        startKoin { modules(module {
            single<AiSettings> { stub(mapOf("getAiDisplayLanguage" to "Finnish", "getCustomTextTransformationSystemPrompt" to customPrompt)) }
            single<LlmStrings> { stub(mapOf("getDefaultTextTransformationSystemPrompt" to rawPrompt)) }
        }) }
        try {
            return AgentExecutor().buildSystemPrompt(AgentPrompt(isTextTransformation = true), AgentContext(
                promptId = IdType(), noteEditorEntityType = noteType?.let { NoteEditorEntityType.STUDYPAD_TEXT }, noteEditorContentType = noteType))
        } finally { stopKoin() }
    }

    private fun formats(prompt: String) = Regex("OUTPUT FORMAT: (\\w+)").findAll(prompt).map { it.groupValues[1] }.toList()

    @Test fun theDefaultPromptNamesNoFormatOfItsOwn() {
        val text = rawPrompt.replace("NO markdown", "") // about the title
        assertFalse(Regex("markdown|html", RegexOption.IGNORE_CASE).containsMatchIn(text), text)
    }

    @Test fun oneFormatIsAskedFor() {
        assertEquals(listOf("HTML"), formats(systemPrompt("HTML")))
        assertEquals(listOf("Markdown"), formats(systemPrompt("MARKDOWN")))
        assertEquals(listOf("Markdown"), formats(systemPrompt(null)), "an AI document")
    }

    @Test fun aPromptOfTheUserGetsTheFormatToo() {
        val prompt = systemPrompt("HTML", customPrompt = "Output the text as markdown.")
        assertTrue(prompt.startsWith("Output the text as markdown."), prompt)
        assertEquals(listOf("HTML"), formats(prompt))
    }
}
