package net.bible.android

import net.bible.android.activity.R
import net.bible.android.platform.AndroidCoreStrings
import net.bible.service.common.CommonUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4354: `Configuration.getLocales()` does not exist on Android 6, our minSdk. Robolectric loads the real API 23
 * framework classes for `sdk = [23]`, so an unguarded call fails here with the same NoSuchMethodError as on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [23, TEST_SDK], qualifiers = "fi-rFI")
class FirstLocaleApi23Test {
    private val app get() = BibleApplication.application

    @After fun reset() {
        CommonUtils.realSharedPreferences.edit().remove("locale_pref").commit()
    }

    /** Every Compose screen reads this through ProvideAppLocals, so a crash here is a crash on every start. */
    @Test fun theAppThemeCanReadTheLanguageTag() {
        assertEquals("fi-FI", CommonUtils.appLanguageTag(app.baseContext))
    }

    @Test fun coreStringsCanReadTheLanguageTag() {
        assertEquals("fi-FI", AndroidCoreStrings(app.baseContext).languageTag)
    }

    @Test fun anAppLanguageCanBeChosen() {
        CommonUtils.realSharedPreferences.edit().putString("locale_pref", "de").commit()
        assertEquals("Ein Fehler ist aufgetreten!", app.getString(R.string.error_occurred))
    }
}
