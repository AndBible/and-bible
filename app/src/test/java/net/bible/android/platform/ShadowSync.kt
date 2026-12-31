package net.bible.android.platform

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.FileDescriptor

/**
 * `fsync` that fails with [errno] when set, as that of a storage that was pulled out does. On a closed descriptor it
 * fails as on a device, so a sync that comes too late is seen.
 */
@Implements(Os::class)
class ShadowSync {
    companion object {
        var errno: Int? = null
        var synced = 0

        @Implementation @JvmStatic
        fun fsync(fd: FileDescriptor) {
            if (!fd.valid()) throw ErrnoException("fsync", OsConstants.EBADF)
            synced++
            errno?.let { throw ErrnoException("fsync", it) }
        }

        /** For `@After`: Robolectric does not reset the shadows of a test. */
        fun reset() {
            errno = null
            synced = 0
        }
    }
}
