package dev.nalinor.lockem.daemon

import android.content.Context
import java.io.File

/** The daemon's program. The codes are the same as in `daemon/src/protocol.h`. */
object DaemonProgram {
    const val EXIT_STARTED: Int = 0
    const val EXIT_UNTRUSTED: Int = 3

    /** Another folder after every installation, so ask each time. */
    fun path(context: Context): String = File(context.applicationInfo.nativeLibraryDir, "liblockemd.so").path
}
