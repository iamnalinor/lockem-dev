package dev.nalinor.lockem.core

import dev.nalinor.lockem.apps.Protection
import dev.nalinor.lockem.hide.HideResult
import java.util.Base64

internal data class LockRecord(
    val status: LockStatus = LockStatus(),
    val generation: Long = 0,
    val answered: Map<String, Long> = emptyMap(),
    val failure: LockReport? = null,
    val reason: String? = null,
    val boot: Long? = null,
    val damaged: Boolean = false,
    val future: Boolean = false,
) {
    override fun toString() = "LockRecord($generation, $status)"

    fun encode(): String =
        buildList {
            add("lockem-lock 1")
            add("generation $generation")
            add("state ${status.state}")
            add("turn ${status.turn}")
            add("paused ${status.paused}")
            add("self ${status.selfHidden}")
            add("waiting ${status.waitingForAccess}")
            if (damaged) add("damaged true")
            reason?.let { add("reason $it") }
            boot?.let { add("boot $it") }
            status.trial?.let { add("trial $it") }
            status.leaving?.let { add("leaving ${it.name.lowercase().replace('_', '-')}") }
            status.release?.let { add("release ${it.from ?: "-"}") }
            status.heldByMode.forEach { (mode, apps) -> apps.forEach { add("held $mode $it") } }
            answered.forEach { (daemon, number) -> add("answered $daemon $number") }
            addReport("report", status.lastReport)
            addReport("notice", failure)
        }.joinToString("\n")

    companion object {
        fun decode(text: String): LockRecord {
            val lines = text.lines()
            require(lines.first().startsWith("lockem-lock "))
            val fields = lines.groupBy({ it.substringBefore(' ') }, { it.substringAfter(' ') })
            val debts =
                fields["held"].orEmpty().groupBy(
                    { Mode.valueOf(it.substringBefore(' ')) },
                    { it.substringAfter(' ') },
                )
            val answers =
                fields["answered"].orEmpty().associate { it.substringBefore(' ') to it.substringAfter(' ').toLong() }
            return LockRecord(
                status = fields.status().copy(heldByMode = debts.mapValues { it.value.toSet() }),
                generation = fields.getValue("generation").single().toLong(),
                answered = answers,
                failure = fields.report("notice"),
                reason = fields["reason"]?.single(),
                boot = fields["boot"]?.single()?.toLong(),
                damaged = fields["damaged"] != null,
                future = lines.first() != "lockem-lock 1",
            )
        }
    }
}

private typealias Fields = Map<String, List<String>>

private fun Fields.status(): LockStatus =
    LockStatus(
        state = LockState.valueOf(getValue("state").single()),
        turn = getValue("turn").single().toLong(),
        paused = getValue("paused").single().toBooleanStrict(),
        selfHidden = getValue("self").single().toBooleanStrict(),
        waitingForAccess = getValue("waiting").single().toBooleanStrict(),
        trial = get("trial")?.single(),
        leaving = get("leaving")?.single()?.let { Leaving.valueOf(it.uppercase().replace('-', '_')) },
        release = get("release")?.single()?.let { RightsRelease(if (it == "-") null else Mode.valueOf(it)) },
        lastReport = report("report"),
    )

private fun MutableList<String>.addReport(
    key: String,
    report: LockReport?,
) {
    when (report) {
        null -> Unit
        LockReport.Completed -> add("$key completed")
        LockReport.Interrupted -> add("$key interrupted")
        is LockReport.Pending -> add("$key pending ${report.saved}")
        is LockReport.Refused -> add("$key refused ${report.refusal}")
        is LockReport.Partial -> add("$key partial")
    }
    if (report is LockReport.Partial) {
        report.failed.forEach { (app, value) -> add("${failureKey(key)} $app ${value.encode()}") }
    }
}

private fun failureKey(key: String) = if (key == "report") "failed" else "notice-failed"

private fun Fields.report(key: String): LockReport? {
    val value = get(key)?.single() ?: return null
    val details = get(failureKey(key)).orEmpty()
    return when (value.substringBefore(' ')) {
        "completed" -> LockReport.Completed
        "interrupted" -> LockReport.Interrupted
        "pending" -> LockReport.Pending(value.substringAfter(' ').toBooleanStrict())
        "refused" -> LockReport.Refused(Refusal.valueOf(value.substringAfter(' ')))
        "partial" -> LockReport.Partial(details.associate(::failureEntry))
        else -> LockReport.Interrupted
    }
}

private fun failureEntry(line: String): Pair<String, HideResult> =
    line.substringBefore(' ') to result(line.substringAfter(' '))

private fun HideResult.encode(): String =
    when (this) {
        HideResult.NoAccess -> "no-access"
        HideResult.Unknown -> "unknown"
        is HideResult.Skipped -> "skipped $protection"
        is HideResult.Failed -> message?.let { "failed ${serialize(it)}" } ?: "failed"
        HideResult.Done, HideResult.Gone -> error("Successful result in failure list")
    }

private fun result(text: String): HideResult =
    when (text.substringBefore(' ')) {
        "no-access" -> HideResult.NoAccess
        "skipped" -> HideResult.Skipped(Protection.valueOf(text.substringAfter(' ')))
        "failed" -> HideResult.Failed(if (' ' in text) deserialize(text.substringAfter(' ')) else null)
        else -> HideResult.Unknown
    }

private fun serialize(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())

private fun deserialize(text: String): String = Base64.getDecoder().decode(text).decodeToString()
