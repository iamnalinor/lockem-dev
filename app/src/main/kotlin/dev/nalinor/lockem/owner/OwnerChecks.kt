package dev.nalinor.lockem.owner

import dev.nalinor.lockem.daemon.PrivilegedShell

private val ownerComponent = Regex("""Device Owner:\s+admin=ComponentInfo\{([^/\s]+)/""")
private val user = Regex("""UserInfo\{(\d+):.*""")
private val accountCount = Regex("""Accounts: (\d+)""")
private val accountRow = Regex("""Account \{name=(.+), type=([^{}]+)\}""")

internal class Unreadable : Exception()

private suspend fun PrivilegedShell.dump(service: String): String {
    val result = run(listOf("dumpsys", service))
    if (result.exitCode != 0 || "DUMP TIMEOUT" in result.output) throw Unreadable()
    return result.output
}

internal suspend fun PrivilegedShell.blockers(): FullState.Blocked? {
    val obstacles = profiles(dump("user"))
    val policy = dump("device_policy")
    if ("Current Device Policy Manager state:" !in policy) throw Unreadable()
    val other = ownerComponent.find(policy)?.groupValues?.get(1)
    if ("Device Owner:" in policy) obstacles += Obstacle.OTHER_OWNER
    return if (obstacles.isEmpty()) null else FullState.Blocked(obstacles, other)
}

private fun profiles(dump: String): MutableSet<Obstacle> {
    val lines = dump.lines().map(String::trim)
    val result = mutableSetOf<Obstacle>()
    var primary = false
    for ((index, line) in lines.withIndex()) {
        if (!line.startsWith("UserInfo{")) continue
        val id = user.matchEntire(line)?.groupValues?.get(1) ?: throw Unreadable()
        if (id == "0") {
            primary = true
        } else {
            result += profile(lines.getOrNull(index + 1))
        }
    }
    if (!primary) throw Unreadable()
    return result
}

private fun profile(line: String?): Obstacle =
    when (line) {
        "Type: android.os.usertype.profile.PRIVATE" -> Obstacle.PRIVATE_SPACE
        "Type: android.os.usertype.profile.MANAGED" -> Obstacle.WORK_PROFILE
        "Type: android.os.usertype.profile.CLONE" -> Obstacle.CLONE
        else -> Obstacle.OTHER_USER
    }

// Read only user zero's counted list. Later sections repeat accounts, including removed ones.
internal fun parseAccounts(dump: String): List<MatchResult> {
    val lines = dump.lines().map(String::trim)
    val start = lines.indexOfFirst { it.startsWith("User UserInfo{0:") }
    val header = accountCount.matchEntire(lines.getOrNull(start + 1).orEmpty())
    val count = header?.groupValues?.get(1)?.toIntOrNull()
    if (start < 0 || count == null || count !in 0..(lines.size - start - 2)) throw Unreadable()
    return List(count) { offset ->
        accountRow.matchEntire(lines[start + 2 + offset]) ?: throw Unreadable()
    }
}

internal suspend fun PrivilegedShell.accountTypes(): List<String> =
    parseAccounts(dump("account")).map { it.groupValues[2] }

internal suspend fun PrivilegedShell.backupEnabled(): Boolean? {
    val result = run(listOf("bmgr", "enabled"))
    if (result.exitCode != 0) return null
    val answers =
        result.output.lineSequence().mapNotNull { line ->
            when (line.trim()) {
                "Backup Manager currently enabled" -> true
                "Backup Manager currently disabled" -> false
                else -> null
            }
        }
    return answers.singleOrNull()
}
