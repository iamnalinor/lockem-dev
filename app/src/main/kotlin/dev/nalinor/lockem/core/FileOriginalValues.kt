package dev.nalinor.lockem.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

class FileOriginalValues(
    private val files: File,
) : OriginalValues {
    private val file = StateFile(files, "original")

    override suspend fun change(
        key: String,
        current: String?,
        until: RestoreAt,
        apply: suspend () -> Unit,
    ): Boolean =
        files.exclusive {
            val values = read() ?: return@exclusive false
            val entry =
                buildJsonObject {
                    put("until", until.name)
                    put("value", current)
                }
            if (key !in values && !save(JsonObject(values + (key to entry)))) return@exclusive false
            apply()
            true
        }

    override suspend fun saved(until: RestoreAt): Map<String, OriginalValue>? =
        files.exclusive {
            read()
                ?.filterValues { it.jsonObject.field("until") == until.name }
                ?.mapValues { OriginalValue(it.value.jsonObject.field("value")) }
        }

    override suspend fun forget(key: String) {
        files.exclusive {
            val values = read() ?: return@exclusive
            if (key in values) save(JsonObject(values - key))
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
