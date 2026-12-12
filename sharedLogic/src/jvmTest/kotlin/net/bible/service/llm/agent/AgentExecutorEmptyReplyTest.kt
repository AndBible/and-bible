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

import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import net.bible.android.database.IdType
import net.bible.service.llm.AgentPrompt
import net.bible.service.llm.ChatMessage
import net.bible.service.llm.LlmProcessingService
import net.bible.service.llm.LlmProviderConfig
import net.bible.service.llm.LlmStrings
import net.bible.service.llm.resolveAdapter
import net.bible.sharedcore.llm.http.LlmHttpResponse
import net.bible.sharedcore.llm.http.LlmHttpTransport
import net.bible.sharedcore.llm.http.LlmTimeouts
import net.bible.sharedcore.platform.AppSettings
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** #4314: a final model reply with no text and no tool call is an error, not a silent (or empty-document) completion. */
class AgentExecutorEmptyReplyTest {
    private var requests = 0

    @AfterTest fun tearDown() = stopKoin()

    private fun run(replies: List<String>, title: String?): List<AgentEvent> {
        val transport = object : LlmHttpTransport {
            override suspend fun postJson(url: String, headers: Map<String, String>, jsonBody: String, timeouts: LlmTimeouts): LlmHttpResponse {
                val body = replies[minOf(requests, replies.size - 1)]
                requests++
                return LlmHttpResponse(200, body, emptyMap())
            }
            override suspend fun get(url: String, headers: Map<String, String>, timeouts: LlmTimeouts): LlmHttpResponse = error("GET")
        }
        val settings = Proxy.newProxyInstance(AppSettings::class.java.classLoader, arrayOf(AppSettings::class.java)) { _, m, _ ->
            when (m.name) { "getStringSet" -> emptySet<String>(); else -> error("Unexpected setting: ${m.name}") }
        } as AppSettings
        val strings = Proxy.newProxyInstance(LlmStrings::class.java.classLoader, arrayOf(LlmStrings::class.java)) { _, m, _ ->
            when (m.name) { "getLlmErrorEmptyResponse" -> "EMPTY"; else -> error("Unexpected string: ${m.name}") }
        } as LlmStrings
        startKoin { modules(module {
            single<LlmHttpTransport> { transport }
            single<AppSettings> { settings }
            single<LlmStrings> { strings }
        }) }
        val provider = LlmProviderConfig(providerType = "CUSTOM", displayName = "Fake", endpoint = "https://example.test/v1")
        val resolved = LlmProcessingService.ResolvedProvider(provider, provider.resolveAdapter(), "m", "key", provider.resolveEndpoint())
        val messages = mutableListOf(ChatMessage(ChatMessage.Role.USER, "Translate"))
        val events = mutableListOf<AgentEvent>()
        val executor = AgentExecutor()
        val flow: Flow<AgentEvent> = flow {
            with(executor) {
                runAgentLoop(AgentPrompt(), messages, emptyList(), resolved.adapter, AgentContext(promptId = IdType()),
                    null, null, resolved, title)
            }
        }
        kotlinx.coroutines.test.runTest { events += flow.toList() }
        return events
    }

    private val empty = """{"choices":[{"message":{"content":""}}]}"""
    private val ok = """{"choices":[{"message":{"content":"Hello"}}]}"""

    @Test fun blankReplyWithoutTitleIsAnErrorAfterOneRetry() {
        val events = run(listOf(empty), title = null)
        assertEquals(2, requests, "same request retried once")
        assertTrue(events.none { it is AgentEvent.Completed || it is AgentEvent.TextResponse })
        assertEquals("EMPTY", assertIs<AgentEvent.Error>(events.last()).message)
    }

    @Test fun blankReplyWithPendingTitleCreatesNoEmptyDocument() {
        val events = run(listOf(empty), title = "My title")
        assertTrue(events.none { it is AgentEvent.CompletedWithDocument })
        assertEquals("EMPTY", assertIs<AgentEvent.Error>(events.last()).message)
    }

    @Test fun retryRecoversWhenSecondReplyHasText() {
        val events = run(listOf(empty, ok), title = null)
        assertEquals(2, requests)
        assertEquals("Hello", assertIs<AgentEvent.Completed>(events.last()).response)
        assertTrue(events.none { it is AgentEvent.Error })
    }
}
