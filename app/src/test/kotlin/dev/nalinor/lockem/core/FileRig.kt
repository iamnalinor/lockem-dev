package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.AppEntry
import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.contract.LockRig
import dev.nalinor.lockem.daemon.DaemonConnection
import dev.nalinor.lockem.fake.FakeAppCatalog
import dev.nalinor.lockem.fake.FakeDaemonClient
import dev.nalinor.lockem.fake.FakeHider
import dev.nalinor.lockem.hide.Presence
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import java.io.File

class FileRig(
    private val files: File,
    initialMode: Mode = Mode.LIGHT,
) : LockRig {
    override val extras = mutableListOf<LockExtra>()
    val phone = FakeHider(setOf("app.a", "app.b", "app.c", "app.other"))
    val daemon = FakeDaemonClient().apply { connect(hasKeys = true, mode = initialMode) }
    private val catalog =
        FakeAppCatalog(phone.apps.keys.map { AppEntry(it, it, false, Protection.NONE) })
    var owner: Boolean
        get() = catalog.isOwner
        set(value) {
            catalog.isOwner = value
        }

    override val hidden: MutableSet<String> =
        object : AbstractMutableSet<String>() {
            private val names get() = phone.apps.filterValues { it == Presence.HIDDEN }.keys
            override val size get() = names.size

            override fun iterator() = names.toMutableSet().iterator()

            override fun add(element: String) = phone.apps.put(element, Presence.HIDDEN) != Presence.HIDDEN

            override fun remove(element: String) = phone.apps.replace(element, Presence.HIDDEN, Presence.VISIBLE)
        }
    override val failures get() = phone.failures
    override val protection get() = catalog.roles

    override var hasAccess: Boolean
        get() = daemon.connection.value is DaemonConnection.Ready
        set(value) {
            if (value) daemon.connect() else daemon.disconnect()
        }

    override var diskWorks: Boolean
        get() = !files.resolve("lock.new").isDirectory
        set(value) {
            val obstruction = files.resolve("lock.new")
            if (value) obstruction.delete() else obstruction.mkdir()
        }

    override var engine = open()
        private set

    init {
        runBlocking {
            val result =
                engine.store.update {
                    it.copy(
                        mode = initialMode,
                        setupDone = true,
                        lockCombo = ComboText("115c,115c,115c"),
                        unlockCombo = ComboText("114c,114c,114c"),
                    )
                }
            check(result == SettingsUpdate.SAVED)
            engine.adopt(DaemonFindings(initialMode, emptySet(), null))
        }
    }

    override fun unknownPresence(app: String) {
        phone.apps[app] = Presence.UNKNOWN
    }

    override fun configure(
        hideSelf: Boolean,
        sameCombos: Boolean,
    ) {
        runBlocking {
            val result =
                engine.store.update {
                    it.copy(hideSelf = hideSelf, unlockCombo = if (sameCombos) it.lockCombo else it.unlockCombo)
                }
            check(result == SettingsUpdate.SAVED)
        }
    }

    override var mode: Mode
        get() = requireNotNull(engine.store.settings.value.mode)
        set(value) {
            runBlocking {
                check(engine.store.update { it.copy(mode = value) } == SettingsUpdate.SAVED)
                daemon.connect(hasKeys = true, mode = value)
            }
        }

    override fun loseSettings() {
        files.resolve("settings").delete()
        files.resolve("settings.old").delete()
    }

    override var apps: Set<String>
        get() {
            val saved = engine.store.settings.value
            return saved.apps.toSet()
        }
        set(value) {
            runBlocking {
                check(engine.store.update { it.copy(apps = value.toList()) } == SettingsUpdate.SAVED)
            }
        }

    fun open() =
        runBlocking {
            PersistentLockEngine.open(files, catalog, Mode.entries.associateWith { phone }, daemon, extras)
        }

    override fun restart(onDisk: LockStatus?) {
        if (onDisk != null) {
            check(StateFile(files, "lock").write(LockRecord(status = onDisk).encode()))
        }
        engine = open()
    }
}

interface LogOwner {
    val files: File

    /** A read waits for all prior writes before JUnit removes the directory. */
    @AfterEach
    fun finishLogWrites() =
        runBlocking<Unit> {
            FileEventLog(files).read()
        }
}
