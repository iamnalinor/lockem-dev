package dev.nalinor.lockem.contract

import dev.nalinor.lockem.daemon.DaemonAbility
import dev.nalinor.lockem.daemon.DaemonClient
import dev.nalinor.lockem.daemon.DaemonConfig
import dev.nalinor.lockem.daemon.TriggerAction
import dev.nalinor.lockem.daemon.TriggerCause
import dev.nalinor.lockem.hide.HideResult

/** The daemon at the other end of a [DaemonClient]. The methods return when the client knows. */
interface DaemonRig {
    val client: DaemonClient

    /** What the daemon still has to return. */
    val held: Set<String>

    /** What the daemon got with [DaemonClient.configure]. */
    val config: DaemonConfig?
    val failures: MutableMap<String, HideResult>

    fun connect(ability: DaemonAbility = DaemonAbility.FULL)

    fun disconnect()

    /** Returns false when the daemon does not listen to this. */
    fun fires(
        action: TriggerAction,
        cause: TriggerCause,
    ): Boolean
}
