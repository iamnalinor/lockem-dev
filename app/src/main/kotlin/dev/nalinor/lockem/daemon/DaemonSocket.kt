package dev.nalinor.lockem.daemon

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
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

internal class DescriptorSocket(
    private val descriptor: ParcelFileDescriptor,
) : DaemonSocket {
    override val input = FileInputStream(descriptor.fileDescriptor)
    override val output = FileOutputStream(descriptor.fileDescriptor)

    init {
        // A frozen daemon must not stop the app: the write fails, and the session ends.
        Os.setsockoptTimeval(
            descriptor.fileDescriptor,
            OsConstants.SOL_SOCKET,
            OsConstants.SO_SNDTIMEO,
            StructTimeval.fromMillis(WRITE_TIMEOUT_MS),
        )
    }

    override fun close() {
        try {
            Os.shutdown(descriptor.fileDescriptor, OsConstants.SHUT_RDWR)
        } catch (_: ErrnoException) {
            // The daemon has closed its end already.
        }
        descriptor.close()
    }

    private companion object {
        const val WRITE_TIMEOUT_MS = 1_000L
    }
}
