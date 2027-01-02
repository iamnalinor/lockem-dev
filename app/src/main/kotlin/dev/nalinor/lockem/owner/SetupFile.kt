package dev.nalinor.lockem.owner

import dev.nalinor.lockem.core.StateFile
import dev.nalinor.lockem.core.load
import dev.nalinor.lockem.core.readJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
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

internal class PreviousAccount(
    val type: String,
    val app: String,
    val count: Int,
)

/** Only the full field belongs to us. The rest of setup belongs to the first-run screens. */
internal class SetupFile(
    files: File,
) {
    private val file = StateFile(files, "setup")
    private val root =
        if (file.exists) {
            file.load(::readJson) ?: throw Unreadable()
        } else {
            buildJsonObject { put("version", 1) }
        }
    private val progress = root["full"]?.jsonObject
    private val steps =
        progress
            ?.get("steps")
            ?.jsonObject
            .orEmpty()
            .toMutableMap()
    var accounts =
        progress
            ?.get("accounts")
            ?.jsonArray
            .orEmpty()
            .map { previous(it.jsonObject) }
        private set

    val interruptedRemoval get() = steps[Step.REMOVE.name]?.jsonPrimitive?.boolean == false
    val restored get() = steps[Step.RESTORE.name]?.jsonPrimitive?.boolean == true

    fun remember(
        types: List<String>,
        packages: Map<String, String>,
    ) {
        mark(Step.LIST, false)
        val counts = types.groupingBy { it }.eachCount()
        val known = accounts.associateBy { it.type }.toMutableMap()
        for ((type, count) in counts) {
            val previous = known[type]?.count ?: 0
            known[type] = PreviousAccount(type, packages[type] ?: throw Unreadable(), maxOf(previous, count))
        }
        accounts = known.values.toList()
        mark(Step.LIST, true)
    }

    fun returning(complete: Boolean?) {
        val current = steps[Step.RETURN.name]?.jsonPrimitive?.boolean
        if (accounts.isNotEmpty() && (current == null || (complete != null && current != complete))) {
            mark(Step.RETURN, complete == true)
        }
    }

    fun mark(
        step: Step,
        verified: Boolean,
    ) {
        if (step == Step.ASSIGN && !verified) steps.remove(Step.RESTORE.name)
        if (step == Step.REMOVE && !verified) steps.remove(Step.RETURN.name)
        steps[step.name] = JsonPrimitive(verified)
        val next =
            buildJsonObject {
                put("steps", JsonObject(steps))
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
        if (!file.write(JsonObject(root + ("full" to next)).toString())) throw IOException()
    }

    private fun previous(row: JsonObject): PreviousAccount =
        PreviousAccount(
            row.getValue("type").jsonPrimitive.content,
            row.getValue("app").jsonPrimitive.content,
            row.getValue("count").jsonPrimitive.int,
        )
}
