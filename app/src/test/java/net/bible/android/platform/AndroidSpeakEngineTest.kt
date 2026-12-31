package net.bible.android.platform

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.sharedcore.platform.speak.SpeakEngineListener
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [TEST_SDK])
class AndroidSpeakEngineTest {
    /** #4432: a refused earcon gets no progress callback, so without a report speech would wait for it forever. */
    @Test
    fun refusedEarconIsReportedAsAnError() {
        val errors = mutableListOf<String>()
        val engine = AndroidSpeakEngine(ApplicationProvider.getApplicationContext(), null, object : SpeakEngineListener {
            override fun onInit(success: Boolean) {}
            override fun onUtteranceStart(utteranceId: String) {}
            override fun onUtteranceDone(utteranceId: String) {}
            override fun onUtteranceError(utteranceId: String) { errors += utteranceId }
        })
        try {
            // TextToSpeech returns ERROR for an earcon that was never registered.
            engine.playEarcon("[unknown]", 0.2f, "id-1")
            assertEquals(listOf("id-1"), errors)
        } finally {
            engine.shutdown()
        }
    }
}
