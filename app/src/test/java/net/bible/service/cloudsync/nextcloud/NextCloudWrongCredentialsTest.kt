package net.bible.service.cloudsync.nextcloud

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.base.ActivityBase
import net.bible.service.cloudsync.CloudSyncUserFacingException
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * #4266 follow-up: Android's Nextcloud sign-in caught every failure and returned false, so a wrong password was silent
 * in automatic passes (CloudSync reports only a [CloudSyncUserFacingException] with `requiresReconnect` there). A
 * refused login (HTTP 401) must be that exception; a server error must stay a quiet failed sign-in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class)
@LooperMode(LooperMode.Mode.LEGACY)
class NextCloudWrongCredentialsTest {
    class SignInActivity : ActivityBase()

    @After fun reset() { DatabaseResetter.resetDatabase() }

    /** Signs in against [server] answering every request with [response]; the result or the sign-in's exception. */
    private fun signInAgainst(response: () -> MockResponse): Result<Boolean> {
        val host = Robolectric.buildActivity(SignInActivity::class.java).setup()
        try {
            MockWebServer().use { server ->
                server.start()
                // The client may retry an authentication challenge: answer every attempt the same way.
                repeat(5) { server.enqueue(response()) }
                // The mock server is plain http, so the https-only guard is bypassed through the adapter's test seam.
                val adapter = NextCloudAdapter(server.url("/").toString(), "me", "wrong", httpsOnly = false,
                    wrongCredentialsMessage = "Wrong username or password.")
                val executor = Executors.newSingleThreadExecutor()
                try {
                    // owncloud posts its completion callback to main; do not block that looper.
                    val signIn = executor.submit<Boolean> { runBlocking { adapter.signIn() } }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (!signIn.isDone && System.nanoTime() < deadline) {
                        shadowOf(android.os.Looper.getMainLooper()).idle()
                        try {
                            signIn.get(10, TimeUnit.MILLISECONDS)
                        } catch (_: TimeoutException) {
                            // Wait briefly for HTTP work before servicing the next main callback.
                        } catch (_: ExecutionException) {
                            // Read below.
                        }
                    }
                    return try {
                        Result.success(signIn.get(1, TimeUnit.SECONDS))
                    } catch (e: ExecutionException) {
                        assertFalse("a refused sign-in leaves the adapter signed out", adapter.signedIn)
                        Result.failure(e.cause!!)
                    }
                } finally {
                    executor.shutdownNow()
                }
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun refusedLoginIsAUserFacingReconnectFailure() {
        val result = signInAgainst {
            MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"Nextcloud\"").build()
        }
        val e = result.exceptionOrNull()
        assertTrue("expected CloudSyncUserFacingException, got $result", e is CloudSyncUserFacingException)
        e as CloudSyncUserFacingException
        assertTrue(e.requiresReconnect)
        assertEquals("Wrong username or password.", e.message)
    }

    @Test fun serverErrorStaysAQuietFailedSignIn() {
        val result = signInAgainst { MockResponse.Builder().code(503).build() }
        assertEquals(Result.success(false), result)
    }
}
