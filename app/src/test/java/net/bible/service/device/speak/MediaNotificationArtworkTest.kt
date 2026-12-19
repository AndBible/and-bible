package net.bible.service.device.speak

import androidx.test.core.app.ApplicationProvider
import net.bible.android.BibleApplication
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The speech notification's artwork must load (PNG in standard, layer-list of a vector in discrete) at a fixed size. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class MediaNotificationArtworkTest {
    @Test fun artworkBitmapIsLoadedAtTheFixedSize() {
        val app: BibleApplication = ApplicationProvider.getApplicationContext()
        val bitmap = mediaNotificationArtwork(app)
        assertNotNull(bitmap)
        assertEquals(MEDIA_NOTIFICATION_ARTWORK_SIZE, bitmap.width)
        assertEquals(MEDIA_NOTIFICATION_ARTWORK_SIZE, bitmap.height)
        assertEquals(512, bitmap.width)
    }
}
