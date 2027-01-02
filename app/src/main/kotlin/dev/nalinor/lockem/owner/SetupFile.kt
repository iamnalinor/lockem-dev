package dev.nalinor.lockem.owner

import dev.nalinor.lockem.core.StateFile
import dev.nalinor.lockem.core.load
import dev.nalinor.lockem.core.readJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException

internal enum class Step { CHECK, LIST, REMOVE, BACKUP, ASSIGN, RESTORE, RETURN }

internal data class PreviousAccount(
    val type: String,
    val app: String,
    val count: Int,
) {
    override fun toString(): String = "PreviousAccount"
}

/** Only the full field belongs to us. The rest of setup belongs to the first-run screens. */
internal class SetupFile(
    files: File,
) {
    private val file = StateFile(files, "setup")
    private val loaded = file.load(::validated)
    private val root = loaded ?: buildJsonObject { put("version", 1) }
    private val progress = root["full"]?.jsonObject
    private val steps =
        progress
            ?.get("steps")
            ?.jsonObject
            .orEmpty()
            .toMutableMap()
    private val refused =
        progress
            ?.get("refused")
            ?.jsonArray
            .orEmpty()
            .map { it.jsonPrimitive.content }
            .toMutableSet()
    var accounts =
        progress
            ?.get("accounts")
            ?.jsonArray
            .orEmpty()
            .map { previous(it.jsonObject) }
        private set

    init {
        if (loaded == null && file.exists) steps["accountsLost"] = JsonPrimitive(true)
    }

    val accountsLost get() = steps["accountsLost"]?.jsonPrimitive?.boolean == true

    fun recount(types: List<String>): FullState {
        val changed = refused.retainAll(types.toSet())
        if (types.isEmpty() && steps[Step.REMOVE.name] == JsonPrimitive(false)) {
            mark(Step.REMOVE, true)
        } else if (changed) {
            save()
        }
        return when {
            types.isEmpty() -> FullState.CanAssign
            refused.isNotEmpty() -> FullState.OpenSettings
            else -> FullState.ConfirmSignOut(types.groupingBy { it }.eachCount())
        }
    }

    fun refuse(type: String): FullState {
        refused += type
        save()
        return FullState.OpenSettings
    }

    fun remember(
        types: List<String>,
        packages: Map<String, String>,
    ) {
        mark(Step.LIST, false)
        val counts = types.groupingBy { it }.eachCount()
        val known = accounts.associateBy { it.type }.toMutableMap()
        for ((type, count) in counts) {
            val previous = known[type]?.count ?: 0
            known[type] = PreviousAccount(type, packages[type].orEmpty(), maxOf(previous, count))
        }
        accounts = known.values.toList()
        mark(Step.LIST, true)
    }

    fun returning(complete: Boolean?) {
        if (accounts.isEmpty()) return
        val current = steps[Step.RETURN.name]?.jsonPrimitive?.boolean
        val next = complete ?: current ?: false
        if (next != current) mark(Step.RETURN, next)
    }

    fun finishReturn(): Boolean {
        if (steps[Step.RETURN.name] != JsonPrimitive(true)) return false
        accounts = emptyList()
        steps.remove(Step.RETURN.name)
        save()
        return true
    }

    /** The owner already exists. Disk pressure must never prevent lifting the backup ban. */
    fun noteOwner(
        step: Step,
        verified: Boolean,
    ) {
        if (steps[step.name] != JsonPrimitive(verified)) {
            steps[step.name] = JsonPrimitive(verified)
            write()
        }
    }

    fun mark(
        step: Step,
        verified: Boolean,
    ) {
        if (step == Step.ASSIGN && !verified) steps.remove(Step.RESTORE.name)
        if (step == Step.REMOVE && !verified) steps.remove(Step.RETURN.name)
        steps[step.name] = JsonPrimitive(verified)
        save()
    }

    private fun save() {
        if (!write()) throw IOException()
    }

    private fun write(): Boolean {
        val next =
            buildJsonObject {
                put("steps", JsonObject(steps))
                putJsonArray("refused") { refused.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("accounts") {
                    for (row in accounts) {
                        add(
                            buildJsonObject {
                                put("type", row.type)
                                put("app", row.app)
                                put("count", row.count)
                            },
                        )
                    }
                }
            }
        return file.write(JsonObject(root + ("full" to next)).toString())
    }
}

private fun validated(text: String): JsonObject {
    val json = readJson(text)
    val full = json["full"]?.jsonObject
    val markers = full?.get("steps")?.jsonObject.orEmpty()
    markers.values.forEach { require(it.jsonPrimitive.booleanOrNull != null) }
    full?.get("accounts")?.jsonArray?.forEach { previous(it.jsonObject) }
    full?.get("refused")?.jsonArray?.forEach { require(it.jsonPrimitive.isString) }
    return json
}

private fun previous(row: JsonObject): PreviousAccount =
    PreviousAccount(
        row.getValue("type").jsonPrimitive.content,
        row.getValue("app").jsonPrimitive.content,
        row.getValue("count").jsonPrimitive.int,
    )
