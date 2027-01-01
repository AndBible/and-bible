package net.bible.android.view.activity.navigation

import net.bible.android.control.navigation.DocumentBibleBooksFactory
import net.bible.android.control.navigation.NavigationControl
import net.bible.android.control.page.PageControl
import net.bible.android.TEST_SDK
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.platform.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = net.bible.android.TestBibleApplication::class, sdk = [TEST_SDK])
class GridPassageHostSupportOptionsTest {
    private val settings = MapAppSettings()
    private val navigationControl = NavigationControl(
        Mockito.mock(PageControl::class.java), Mockito.mock(DocumentBibleBooksFactory::class.java),
        settings, net.bible.test.testCoreStrings(),
    )

    private fun load() = initialGridOptions(navigationControl, true, settings)
    private fun save(options: GridOptions) = persistGridOptions(options, navigationControl, settings)

    @Test fun fullScreen_is_not_chosen_by_default() = assertNull(load().fullScreen)

    @Test fun fullScreen_choice_is_remembered_both_ways() {
        save(load().copy(fullScreen = true))
        assertEquals(true, load().fullScreen)
        save(load().copy(fullScreen = false))
        assertEquals(false, load().fullScreen)
    }

    @Test fun saving_another_option_does_not_choose_a_presentation() {
        save(load().copy(longNames = true))
        assertTrue(load().longNames)
        assertNull(load().fullScreen)
    }

    @Test fun high_contrast_is_off_by_default_and_remembered() {
        assertFalse(load().highContrast)
        save(load().copy(highContrast = true))
        assertTrue(load().highContrast)
        save(load().copy(longNames = true))
        assertTrue("another option keeps it", load().highContrast)
        save(load().copy(highContrast = false))
        assertFalse(load().highContrast)
    }

    /** Versions before #4411 stored false whenever any other option changed. */
    @Test fun a_false_stored_by_an_earlier_version_is_not_a_choice() {
        settings.setBoolean("book_grid_full_screen", false)
        assertNull(load().fullScreen)
    }

    @Test fun a_true_stored_by_an_earlier_version_is_a_choice() {
        settings.setBoolean("book_grid_full_screen", true)
        assertEquals(true, load().fullScreen)
        save(load().copy(fullScreen = false))
        assertEquals(false, load().fullScreen)
    }

    private class MapAppSettings : AppSettings {
        private val values = mutableMapOf<String, Any?>()
        override fun getString(key: String, default: String?) = values[key] as? String ?: default
        override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
        override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
        override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
        override fun getDouble(key: String, default: Double) = values[key] as? Double ?: default
        override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default
        override fun setString(key: String, value: String?) { values[key] = value }
        override fun setLong(key: String, value: Long?) { values[key] = value }
        override fun setInt(key: String, value: Int?) { values[key] = value }
        override fun setBoolean(key: String, value: Boolean?) { values[key] = value }
        override fun setDouble(key: String, value: Double?) { values[key] = value }
        override fun setFloat(key: String, value: Float?) { values[key] = value }
    }
}
