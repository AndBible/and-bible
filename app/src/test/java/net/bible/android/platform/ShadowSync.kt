package net.bible.android.platform

import android.system.ErrnoException
import android.system.Os
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.FileDescriptor

/**
 * `fsync` that fails with [errno] when set, as that of a storage that was pulled out does. A sync of a closed
 * descriptor is an [AssertionError]: the `EBADF` of a device is also what some providers answer for "not supported",
 * so the code under test forgives it and would hide a sync that comes too late.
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
