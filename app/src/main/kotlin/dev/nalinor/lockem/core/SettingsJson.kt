package dev.nalinor.lockem.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal fun Settings.encode(): String =
    buildJsonObject {
        put("version", 1)
        put("revision", revision)
        put("mode", mode?.name)
        put("setupDone", setupDone)
        putJsonArray("apps") { apps.forEach { add(JsonPrimitive(it)) } }
        put("hideSelf", hideSelf)
        put("lockCombo", lockCombo?.value)
        put("unlockCombo", unlockCombo?.value)
        put("vibrate", vibrate)
        put("autoLock", autoLock.name)
        put("closePrivateSpace", closePrivateSpace)
        put("requirePin", requirePin)
        put("hideDeveloperOptions", hideDeveloperOptions)
        put("restoreIcons", restoreIcons)
        put("protectEntry", protectEntry)
        put("trainingReminders", trainingReminders)
    }.toString()

private val defaults by lazy { readJson(Settings().encode()) }

internal fun readSettings(text: String): Settings {
    val saved = readJson(text)
    val json = defaults + saved

    fun field(key: String) = json.getValue(key).jsonPrimitive
    return Settings(
        revision = field("revision").long,
        mode = field("mode").contentOrNull?.let(Mode::valueOf),
        setupDone = field("setupDone").boolean,
        apps = saved.getValue("apps").jsonArray.map { it.jsonPrimitive.content },
        hideSelf = field("hideSelf").boolean,
        lockCombo = field("lockCombo").contentOrNull?.let(::ComboText),
        unlockCombo = field("unlockCombo").contentOrNull?.let(::ComboText),
        vibrate = field("vibrate").boolean,
        autoLock = AutoLock.valueOf(field("autoLock").content),
        closePrivateSpace = field("closePrivateSpace").boolean,
        requirePin = field("requirePin").boolean,
        hideDeveloperOptions = field("hideDeveloperOptions").boolean,
        restoreIcons = field("restoreIcons").boolean,
        protectEntry = field("protectEntry").boolean,
        trainingReminders = field("trainingReminders").boolean,
    )
}

internal fun readJson(text: String): JsonObject {
    val obj = Json.parseToJsonElement(text).jsonObject
    require(obj["version"] == JsonPrimitive(1))
    return obj
}

internal fun <T> StateFile.load(parse: (String) -> T): T? =
    parseOrNull(read(), parse) ?: parseOrNull(read(backup = true), parse)

// Bad enum names, missing fields and malformed numbers all make this copy unusable.
@Suppress("TooGenericExceptionCaught")
internal fun <T> parseOrNull(
    text: String?,
    parse: (String) -> T,
): T? =
    try {
        text?.let(parse)
    } catch (_: RuntimeException) {
        null
    }
