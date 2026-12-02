package net.bible.service.readingplan

import net.bible.android.control.readingplan.convertReadingVersification
import net.bible.android.control.versification.TestData
import org.crosswire.jsword.versification.system.Versifications
import org.hamcrest.MatcherAssert
import org.hamcrest.Matchers
import org.junit.Test

class VersificationConverterTest {
    @Test
    fun testKjvaToVulgPsalmConversion() {
        val key = PassageReader(TestData.KJVA).getKey("Ps.23")
        val vulg = Versifications.instance().getVersification("Vulg")
        val converted = convertReadingVersification(key, vulg).single()

        MatcherAssert.assertThat(
            converted.osisRef,
            Matchers.equalTo("Ps.22")
        )
    }
}
