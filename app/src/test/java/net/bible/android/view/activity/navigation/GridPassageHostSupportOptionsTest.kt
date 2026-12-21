package net.bible.android.view.activity.navigation

import net.bible.android.control.navigation.DocumentBibleBooksFactory
import net.bible.android.control.navigation.NavigationControl
import net.bible.android.control.page.PageControl
import net.bible.android.TEST_SDK
import net.bible.sharedcore.navigation.GridOptions
import net.bible.sharedcore.platform.AppSettings
import org.junit.Assert.assertFalse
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

    @Test fun initialGridOptions_fullScreen_defaults_false() {
        assertFalse(initialGridOptions(navigationControl, true, settings).fullScreen)
        settings.setBoolean("book_grid_full_screen", true)
        assertTrue(initialGridOptions(navigationControl, true, settings).fullScreen)
    }

    @Test fun persistGridOptions_writes_full_screen() {
        val options = GridOptions(
            showScripture = true, alphabetical = false, ltr = false, groupByCategory = false,
            longNames = false, showProgress = true, fullScreen = true,
        )
        persistGridOptions(options, navigationControl, settings)
        assertTrue(settings.getBoolean("book_grid_full_screen", false))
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
