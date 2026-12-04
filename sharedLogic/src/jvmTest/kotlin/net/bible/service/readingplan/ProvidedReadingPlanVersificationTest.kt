package net.bible.service.readingplan

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import net.bible.android.database.readingplan.ReadingPlanDao
import net.bible.service.db.readingplan.ReadingPlanRepository
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.readingplan.ReadingPlanSource
import net.bible.sharedlogic.platform.AddonReadingPlan
import net.bible.sharedlogic.platform.LocalCalendar
import okio.Path.Companion.toPath
import org.crosswire.jsword.book.Book
import java.io.File
import java.lang.reflect.Proxy
import org.crosswire.jsword.passage.KeyUtil
import org.crosswire.jsword.versification.VersificationConverter
import org.crosswire.jsword.versification.system.Versifications
import kotlin.test.Test
import kotlin.test.assertEquals

/** A module-supplied plan sets its versification only in the book's conf, not in the plan file. */
class ProvidedReadingPlanVersificationTest {
    @Test
    fun infoUsesVersificationFromProvidedModuleConf() = runBlocking {
        val dir = File.createTempFile("provided-plan", "").apply { delete(); mkdirs() }
        val planFile = File(dir, "modplan.properties").apply { writeText("# Mod plan\n1=Joel.1\n2=Joel.2\n") }
        val book = Proxy.newProxyInstance(Book::class.java.classLoader, arrayOf(Book::class.java)) { _, m, a ->
            when (m.name) {
                "getProperty" -> if (a[0] == "Versification") "German" else null
                "getName" -> "Module plan"
                else -> error("Unexpected book call: ${m.name}")
            }
        } as Book
        val plan = AddonReadingPlan(book, "modplan.properties", false, planFile.absolutePath.toPath())
        val source = object : ReadingPlanSource {
            override fun builtInPlanCodes() = emptyList<String>()
            override fun openBuiltInPlan(code: String): String? = null
        }
        val scope = AppCoroutineScope()
        val calendar = unused<LocalCalendar>()
        val repo = ReadingPlanRepository({ unused<ReadingPlanDao>() }, scope, calendar)
        val dao = ReadingPlanTextFileDao(source, repo, unused<CoreStrings>(), calendar,
            { "/nonexistent-provided-plans".toPath() }, { mapOf("modplan" to plan) })
        try {
            val reading = dao.getReading("modplan", 1)
            assertEquals("German", reading.readingPlanInfo.versification!!.name)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            dir.deleteRecursively()
        }
    }

    /** Issue #4256: conf says KJVA, the plan file has no Versification line, the reading Bible is Vulgate. */
    @Test
    fun kjvaConfPsalm23IsShownAsVulgatePsalm22() = runBlocking {
        val dir = File.createTempFile("provided-plan", "").apply { delete(); mkdirs() }
        val planFile = File(dir, "TestPlanKJVA.properties").apply { writeText("1=Ps.23\n") }
        val book = Proxy.newProxyInstance(Book::class.java.classLoader, arrayOf(Book::class.java)) { _, m, a ->
            when (m.name) {
                "getProperty" -> if (a[0] == "Versification") "KJVA" else null
                "getName" -> "Test plan"
                else -> error("Unexpected book call: ${m.name}")
            }
        } as Book
        val plan = AddonReadingPlan(book, "TestPlanKJVA.properties", false, planFile.absolutePath.toPath())
        val source = object : ReadingPlanSource {
            override fun builtInPlanCodes() = emptyList<String>()
            override fun openBuiltInPlan(code: String): String? = null
        }
        val scope = AppCoroutineScope()
        val calendar = unused<LocalCalendar>()
        val repo = ReadingPlanRepository({ unused<ReadingPlanDao>() }, scope, calendar)
        val dao = ReadingPlanTextFileDao(source, repo, unused<CoreStrings>(), calendar,
            { "/nonexistent-provided-plans".toPath() }, { mapOf("TestPlanKJVA" to plan) })
        try {
            val reading = dao.getReading("TestPlanKJVA", 1)
            assertEquals("KJVA", reading.readingPlanInfo.versification!!.name)
            val vulg = Versifications.instance().getVersification("Vulg")!!
            val shown = reading.forVersification(vulg)
            assertEquals("Ps.22.1-Ps.22.6", rangeOf(shown.getReadingKey(1)))
            val converted = VersificationConverter().convert(reading.getReadingKey(1), vulg)
            assertEquals("Ps.22.1-Ps.22.6", rangeOf(converted))
        } finally {
            scope.coroutineContext[Job]?.cancel()
            dir.deleteRecursively()
        }
    }

    private fun rangeOf(key: org.crosswire.jsword.passage.Key): String {
        val verses = KeyUtil.getPassage(key)!!.map { it as org.crosswire.jsword.passage.Verse }
        return "${verses.first().getOsisID()}-${verses.last().getOsisID()}"
    }

    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, _ -> if (method.name == "getPlan") null else error("Unexpected fixture call: ${method.name}") } as T
}
