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

package net.bible.android.view.activity.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.llm.LlmConfiguredModel
import net.bible.service.llm.LlmProviderConfig
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #4273: adding a provider/model pair that is already configured must not violate the UNIQUE index. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class SaveDuplicateModelTest {
    @After fun tearDown() = DatabaseResetter.resetDatabase()

    private val db get() = DatabaseContainer.instance.aiSettingsDb

    private suspend fun provider() = LlmProviderConfig(providerType = "CUSTOM", displayName = "P").also {
        db.llmProviderConfigDao().insert(it)
    }

    @Test fun savingTheSamePairTwiceLeavesOneRow() = runBlocking {
        val p = provider()
        val service = LlmModelServiceImpl()
        service.saveModel(null, p.id.toString(), "my-model", "1", "2", false)
        service.saveModel(null, p.id.toString(), " my-model ", "3", "4", false)
        assertEquals(1, db.llmConfiguredModelDao().getByProvider(p.id).size)
    }

    @Test fun aLegacyRowWithARandomIdIsAlsoRecognised() = runBlocking {
        val p = provider()
        db.llmConfiguredModelDao().insert(LlmConfiguredModel(providerConfigId = p.id, modelId = "old", orderNumber = 0))
        LlmModelServiceImpl().saveModel(null, p.id.toString(), "old", null, null, false)
        assertEquals(1, db.llmConfiguredModelDao().getByProvider(p.id).size)
    }

    @Test fun duplicateWithSetDefaultMakesTheExistingModelDefault() = runBlocking {
        val p = provider()
        val service = LlmModelServiceImpl()
        service.saveModel(null, p.id.toString(), "a", "1", "2", false)
        service.saveModel(null, p.id.toString(), "b", "1", "2", false)
        service.saveModel(null, p.id.toString(), "a", "1", "2", true)
        val a = db.llmConfiguredModelDao().getByProvider(p.id).single { it.modelId == "a" }
        assertEquals(a.id, CommonUtils.aiSettings.defaultModelId)
        assertEquals(2, db.llmConfiguredModelDao().getByProvider(p.id).size)
    }

    @Test fun concurrentSavesOfTheSamePairLeaveOneRowAndDoNotThrow() = runBlocking {
        val p = provider()
        val service = LlmModelServiceImpl()
        repeat(5) { round ->
            val model = "m$round"
            (1..4).map {
                async(Dispatchers.Default) { service.saveModel(null, p.id.toString(), model, "1", "2", false) }
            }.awaitAll()
            assertEquals(1, db.llmConfiguredModelDao().getByProvider(p.id).count { it.modelId == model })
        }
    }
}
