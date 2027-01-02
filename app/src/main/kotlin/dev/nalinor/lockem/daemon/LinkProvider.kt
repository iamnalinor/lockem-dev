package dev.nalinor.lockem.daemon

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Takes the app's end of a new session. [uid] says who the daemon is: root or shell. */
fun interface DaemonAcceptor {
    fun accept(
        uid: Int,
        socket: DaemonSocket,
    )
}

/** Where [LinkProvider] finds the client of this process. */
object DaemonLink {
    private const val START_SECONDS = 3L
    private val acceptor = CompletableFuture<DaemonAcceptor>()

    /** Once for a process, when it starts. */
    fun listen(acceptor: DaemonAcceptor) {
        this.acceptor.complete(acceptor)
    }

    /** Android opens providers before `Application.onCreate`, so the first call may come too early. */
    internal fun offer(
        uid: Int,
        socket: DaemonSocket,
    ): Boolean =
        try {
            acceptor.get(START_SECONDS, TimeUnit.SECONDS).accept(uid, socket)
            true
        } catch (_: TimeoutException) {
            socket.close()
            false
        }
}

/**
 * The only way in for the daemon, which starts this process when it is not running. The manifest lets
 * in only those who have `INTERACT_ACROSS_USERS_FULL`, and [call] only ADB and root.
 */
class LinkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    /** An answer means yes, null means no. */
    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        // Before anything in `extras` is read.
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID && uid != Process.ROOT_UID) throw SecurityException("not the daemon")
        val accepted =
            when (method) {
                METHOD_ATTACH -> extras?.socket()?.let { DaemonLink.offer(uid, it) } ?: false
                METHOD_HOLD -> true
                else -> false
            }
        return if (accepted) Bundle() else null
    }

    private fun Bundle.socket(): DaemonSocket? {
        val descriptor =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                getParcelable(EXTRA_SOCKET, ParcelFileDescriptor::class.java)
            } else {
                @Suppress("DEPRECATION")
                getParcelable(EXTRA_SOCKET)
            }
        return try {
            descriptor?.let(::DescriptorSocket)
        } catch (_: ErrnoException) {
            descriptor?.close()
            null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    internal companion object {
        const val AUTHORITY_SUFFIX = ".link"
        const val METHOD_ATTACH = "attach"
        const val METHOD_HOLD = "hold"
        const val EXTRA_SOCKET = "socket"
    }
}
