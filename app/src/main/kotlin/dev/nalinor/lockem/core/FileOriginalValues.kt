package dev.nalinor.lockem.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

class FileOriginalValues(
    private val files: File,
) : OriginalValues {
    private val file = StateFile(files, "original")

    override suspend fun change(
        key: String,
        current: String?,
        until: RestoreAt,
        apply: suspend () -> Unit,
    ): Boolean {
        var applying = false
        return try {
            files.exclusive {
                val values = read() ?: return@exclusive false
                val entry =
                    buildJsonObject {
                        put("until", until.name)
                        put("value", current)
                    }
                if (key !in values && !save(JsonObject(values + (key to entry)))) return@exclusive false
                applying = true
                apply()
                true
            }
        } catch (failure: IOException) {
            if (applying) throw failure
            false
        }
    }

    override suspend fun saved(until: RestoreAt): Map<String, OriginalValue>? =
        try {
            files.exclusive {
                read()
                    ?.filterValues { it.jsonObject.field("until") == until.name }
                    ?.mapValues { OriginalValue(it.value.jsonObject.field("value")) }
            }
        } catch (_: IOException) {
            null
        }

    override suspend fun forget(key: String) {
        try {
            files.exclusive {
                val values = read() ?: return@exclusive
                if (key in values) save(JsonObject(values - key))
            }
        } catch (_: IOException) {
            // The original stays on disk for a later verified return.
        }
    }

    private fun JsonObject.field(name: String): String? = getValue(name).jsonPrimitive.contentOrNull

    private fun read(): JsonObject? =
        if (file.exists) {
            file.load { readJson(it).getValue("values").jsonObject }
        } else {
            JsonObject(emptyMap())
        }

    private fun save(values: JsonObject): Boolean {
        val json =
            buildJsonObject {
                put("version", 1)
                put("values", values)
            }
        return file.write(json.toString())
    }
}
