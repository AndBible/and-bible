package net.bible.service.llm.tools

import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.service.common.CommonUtils
import net.bible.service.sword.knowledgegraph.KnowledgeGraphBookManager
import net.bible.sharedlogic.knowledgegraph.KgAvailability
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.crosswire.jsword.book.Books

/** The tools get a document from `Books.getBook`, which takes initials in any case, and names. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class AiDocumentFilterTest {
    @After fun tearDown() {
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Absent }
        DatabaseResetter.resetDatabase()
    }

    @Test fun theKnowledgeGraphIsNotAllowedUnderAnyNameThatFindsIt() {
        KnowledgeGraphBookManager.syncRegistration { KgAvailability.Available(emptySet(), emptySet(), "test") }
        val book = KnowledgeGraphBookManager.book
        for (name in listOf(book.initials, book.initials.lowercase(), book.name, book.name.uppercase())) {
            assertTrue(name, Books.installed().getBook(name) === book)
            assertFalse(name, AiDocumentFilter.isAllowed(name))
        }
    }

    @Test fun anExcludedDocumentIsExcludedUnderAnyNameThatFindsIt() {
        val kjv = Books.installed().getBook("KJV")
        assertNotNull("test modules must provide KJV", kjv)
        val previous = CommonUtils.aiSettings.aiExcludedDocuments
        try {
            CommonUtils.aiSettings.aiExcludedDocuments = setOf("KJV")
            for (name in listOf("KJV", "kjv", "Kjv", kjv!!.name)) {
                assertFalse(name, AiDocumentFilter.isAllowed(name))
            }
            assertTrue(AiDocumentFilter.isAllowed("NoSuchDocument"))
        } finally {
            CommonUtils.aiSettings.aiExcludedDocuments = previous
        }
    }
}
