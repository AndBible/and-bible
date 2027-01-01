package net.bible.android.platform

import android.system.ErrnoException
import android.system.Os
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.FileDescriptor

/**
 * `fsync` that fails with [errno] when set, as that of a storage that was pulled out does. A sync of a closed
 * descriptor is an [AssertionError] and not the `EBADF` of a device: a sync that comes too late is a bug of the code
 * under test, and must not pass for a failure of the storage.
 */
@Implements(Os::class)
class ShadowSync {
    companion object {
        var errno: Int? = null
        var synced = 0

        @Implementation @JvmStatic
        fun fsync(fd: FileDescriptor) {
            if (!fd.valid()) throw AssertionError("fsync after close")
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
