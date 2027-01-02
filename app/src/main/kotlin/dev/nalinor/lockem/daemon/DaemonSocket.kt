package dev.nalinor.lockem.daemon

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/** One end of a session. [close] also ends a read that waits in another thread. */
interface DaemonSocket : Closeable {
    val input: InputStream
    val output: OutputStream
}

/**
 * The daemon has limited how long a write may take, so a frozen one does not stop the app: the write
 * fails, and the session ends. Android does not let an app set it on a socket made by ADB.
 */
internal class DescriptorSocket(
    private val descriptor: ParcelFileDescriptor,
) : DaemonSocket {
    override val input = FileInputStream(descriptor.fileDescriptor)
    override val output = FileOutputStream(descriptor.fileDescriptor)

    override fun close() {
        try {
            Os.shutdown(descriptor.fileDescriptor, OsConstants.SHUT_RDWR)
        } catch (_: ErrnoException) {
            // The daemon has closed its end already.
        }
        descriptor.close()
    }
}
