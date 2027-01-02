package dev.nalinor.lockem.daemon

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

class ComboRecognizerTest {
    @TestFactory
    fun sharedCases(): List<DynamicTest> {
        val cases = loadCases(locateCasesFile())
        check(cases.isNotEmpty()) { "No cases loaded from combo_cases.txt" }
        return cases.map { testCase ->
            DynamicTest.dynamicTest(testCase.name) {
                runCase(testCase)
            }
        }
    }

    @Test
    fun repeatedCloseAndUseAfterClose() {
        val recognizer = ComboRecognizer()
        recognizer.close()
        recognizer.close()
        assertThrows(IllegalStateException::class.java) { recognizer.reset() }
        assertThrows(IllegalStateException::class.java) { recognizer.setTarget(null) }
        assertThrows(IllegalStateException::class.java) { recognizer.startRecording() }
        assertThrows(IllegalStateException::class.java) {
            recognizer.feed(0L, Combo.KEY_VOLUME_UP, true)
        }
        assertThrows(IllegalStateException::class.java) { recognizer.recordedCombo() }
    }

    @Test
    fun concurrentCloseDoesNotCrashOrCorrupt() {
        val target = checkNotNull(Combo.parse("115c,114c,115c"))
        val unexpected = AtomicReference<Throwable?>(null)
        repeat(CONCURRENT_ROUNDS) { round ->
            val recognizer = ComboRecognizer()
            val start = CountDownLatch(1)
            val threads =
                listOf(
                    Thread {
                        start.await()
                        runCatchingRace(unexpected) {
                            repeat(CONCURRENT_OPS) { step ->
                                recognizer.feed(step * 10L, Combo.KEY_VOLUME_UP, step % 2 == 0)
                            }
                        }
                    },
                    Thread {
                        start.await()
                        runCatchingRace(unexpected) {
                            repeat(CONCURRENT_OPS) { step ->
                                if (step % 2 == 0) {
                                    recognizer.setTarget(target)
                                } else {
                                    recognizer.reset()
                                }
                            }
                        }
                    },
                    Thread {
                        start.await()
                        runCatchingRace(unexpected) {
                            if (round % 2 == 0) {
                                Thread.yield()
                            }
                            recognizer.close()
                            recognizer.close()
                        }
                    },
                )
            threads.forEach(Thread::start)
            start.countDown()
            threads.forEach(Thread::join)
            recognizer.close()
        }
        unexpected.get()?.let { throw it }
    }

    @Test
    fun parseRejectsHugeString() {
        val huge = "115c,".repeat(HUGE_REPEAT_COUNT)
        assertNull(Combo.parse(huge))
    }

    @Test
    fun validateInvalidDepthMatchesCLengthAndInvalidFlags() {
        val threeWithBadDepth =
            Combo(
                listOf(
                    ComboPress(Combo.KEY_VOLUME_UP, ComboKeyKind.CLICK, depth = 13, withPrevious = false),
                    ComboPress(Combo.KEY_VOLUME_DOWN, ComboKeyKind.CLICK, depth = 0, withPrevious = false),
                    ComboPress(Combo.KEY_VOLUME_UP, ComboKeyKind.CLICK, depth = 0, withPrevious = false),
                ),
            )
        assertEquals(
            ComboValidation(setOf(ComboValidationError.INVALID), emptySet()),
            threeWithBadDepth.validate(),
        )

        val twoWithBadDepth =
            Combo(
                listOf(
                    ComboPress(Combo.KEY_VOLUME_UP, ComboKeyKind.CLICK, depth = 13, withPrevious = false),
                    ComboPress(Combo.KEY_VOLUME_DOWN, ComboKeyKind.CLICK, depth = 0, withPrevious = false),
                ),
            )
        assertEquals(
            ComboValidation(setOf(ComboValidationError.TOO_SHORT, ComboValidationError.INVALID), emptySet()),
            twoWithBadDepth.validate(),
        )

        val thirteenWithBadDepth =
            Combo(
                List(Combo.MAX_PRESSES + 1) { index ->
                    ComboPress(
                        keyCode = if (index % 2 == 0) Combo.KEY_VOLUME_UP else Combo.KEY_VOLUME_DOWN,
                        kind = ComboKeyKind.CLICK,
                        depth = if (index == 0) 13 else 0,
                        withPrevious = false,
                    )
                },
            )
        assertEquals(
            ComboValidation(setOf(ComboValidationError.TOO_LONG, ComboValidationError.INVALID), emptySet()),
            thirteenWithBadDepth.validate(),
        )
    }

    private fun runCatchingRace(
        unexpected: AtomicReference<Throwable?>,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (_: IllegalStateException) {
            // Expected once another thread closes the recognizer.
        } catch (error: Throwable) {
            unexpected.compareAndSet(null, error)
        }
    }

    private data class RawLine(
        val lineNo: Int,
        val raw: String,
    )

    private data class CaseBlock(
        val name: String,
        val lines: List<RawLine>,
    )

    private fun locateCasesFile(): Path {
        val candidates =
            listOf(
                Path.of("daemon/tests/combo_cases.txt"),
                Path.of("../daemon/tests/combo_cases.txt"),
            )
        return candidates.firstOrNull(Files::isRegularFile)
            ?: error("Could not locate daemon/tests/combo_cases.txt from ${Path.of("").toAbsolutePath()}")
    }

    private fun loadCases(path: Path): List<CaseBlock> {
        val blocks = mutableListOf<CaseBlock>()
        var currentName: String? = null
        val currentLines = mutableListOf<RawLine>()

        Files.readAllLines(path).forEachIndexed { idx, line ->
            val lineNo = idx + 1
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                return@forEachIndexed
            }
            if (trimmed.startsWith("case ")) {
                check(currentName == null) { "Line $lineNo: nested case without end" }
                currentName = trimmed.removePrefix("case ")
                currentLines.clear()
            } else if (trimmed == "end") {
                val name = checkNotNull(currentName) { "Line $lineNo: end without case" }
                blocks.add(CaseBlock(name, currentLines.toList()))
                currentName = null
                currentLines.clear()
            } else {
                check(currentName != null) { "Line $lineNo: directive outside case: $line" }
                currentLines.add(RawLine(lineNo, line))
            }
        }
        check(currentName == null) { "Unterminated case '$currentName' at EOF" }
        return blocks
    }

    private fun runCase(testCase: CaseBlock) {
        ComboRecognizer().use { recognizer ->
            for (entry in testCase.lines) {
                executeDirective(testCase.name, entry.lineNo, entry.raw, recognizer)
            }
        }
    }

    private fun executeDirective(
        caseName: String,
        lineNo: Int,
        raw: String,
        recognizer: ComboRecognizer,
    ) {
        val loc = "$caseName:$lineNo"
        if (raw.startsWith("parse_err |")) {
            check(raw.length >= PARSE_ERR_MIN_LEN && raw.endsWith("|")) { "$loc: malformed parse_err" }
            val payload = raw.substring(PARSE_ERR_PREFIX_LEN, raw.length - 1)
            assertNull(Combo.parse(payload), "$loc: expected parse failure for |$payload|")
            return
        }

        val line = raw.trim()
        when {
            line == "mode record" -> recognizer.startRecording()
            line == "reset" -> recognizer.reset()
            line.startsWith("target ") -> handleTarget(loc, line.removePrefix("target "), recognizer)
            line.startsWith("target_presses ") -> handleTargetPresses(line, recognizer)
            line.startsWith("down ") -> handleFeed(loc, line.removePrefix("down "), true, recognizer)
            line.startsWith("up ") -> handleFeed(loc, line.removePrefix("up "), false, recognizer)
            line.startsWith("recorded ") -> handleRecorded(loc, line.removePrefix("recorded "), recognizer)
            line.startsWith("recorded_presses ") -> handleRecordedPresses(loc, line, recognizer)
            line.startsWith("validate_recorded ") -> handleValidateRecorded(loc, line, recognizer)
            line.startsWith("parse_ok ") -> handleParseOk(loc, line.removePrefix("parse_ok "))
            line.startsWith("validate_parsed ") -> handleValidateParsed(loc, line.removePrefix("validate_parsed "))
            line.startsWith("validate_presses ") -> handleValidatePresses(loc, line.removePrefix("validate_presses "))
            line.startsWith("format_err ") -> handleFormatErr(loc, line.removePrefix("format_err "))
            else -> fail<Unit>("$loc: unknown directive '$line'")
        }
    }

    private fun parseOrFail(
        loc: String,
        text: String,
    ): Combo {
        val parsed = Combo.parse(text)
        assertNotNull(parsed, "$loc: failed to parse '$text'")
        return checkNotNull(parsed)
    }

    private fun handleTarget(
        loc: String,
        arg: String,
        recognizer: ComboRecognizer,
    ) {
        if (arg == "none") {
            recognizer.setTarget(null)
        } else {
            recognizer.setTarget(parseOrFail(loc, arg))
        }
    }

    private fun handleTargetPresses(
        line: String,
        recognizer: ComboRecognizer,
    ) {
        recognizer.setTarget(Combo(parsePressList(line.removePrefix("target_presses "))))
    }

    private fun handleFeed(
        loc: String,
        args: String,
        isDown: Boolean,
        recognizer: ComboRecognizer,
    ) {
        val parts = args.split(WHITESPACE)
        val expected = parseExpectedEvent(loc, parts)
        val actual = recognizer.feed(parts[0].toLong(), parts[1].toInt(), isDown)
        assertEquals(expected, actual, "$loc: feed(${if (isDown) "down" else "up"} ${parts[0]} ${parts[1]})")
    }

    private fun parseExpectedEvent(
        loc: String,
        parts: List<String>,
    ): ComboEvent {
        if (parts.size == 2) {
            return ComboEvent.NONE
        }
        require(parts.size == 4 && parts[2] == "expect") { "$loc: invalid down/up syntax: $parts" }
        return ComboEvent.valueOf(parts[3])
    }

    private fun handleRecorded(
        loc: String,
        arg: String,
        recognizer: ComboRecognizer,
    ) {
        val expected = if (arg == "empty") "" else arg
        assertEquals(expected, recognizer.recordedCombo().format(), "$loc: recorded")
    }

    private fun handleRecordedPresses(
        loc: String,
        line: String,
        recognizer: ComboRecognizer,
    ) {
        val expected = parsePressList(line.removePrefix("recorded_presses "))
        assertEquals(expected, recognizer.recordedCombo().presses, "$loc: recorded_presses")
    }

    private fun handleValidateRecorded(
        loc: String,
        line: String,
        recognizer: ComboRecognizer,
    ) {
        val expected = parseValidation(line.removePrefix("validate_recorded "))
        assertEquals(expected, recognizer.recordedCombo().validate(), "$loc: validate_recorded")
    }

    private fun handleParseOk(
        loc: String,
        text: String,
    ) {
        val parsed = parseOrFail(loc, text)
        assertEquals(text, parsed.format(), "$loc: round-trip format for '$text'")
    }

    private fun handleValidateParsed(
        loc: String,
        args: String,
    ) {
        val parts = args.split(WHITESPACE)
        require(parts.size == 2) { "$loc: invalid validate_parsed syntax" }
        val parsed = parseOrFail(loc, parts[0])
        assertEquals(parseValidation(parts[1]), parsed.validate(), "$loc: validate('${parts[0]}')")
    }

    private fun handleValidatePresses(
        loc: String,
        args: String,
    ) {
        val parts = args.split(WHITESPACE)
        require(parts.size == 2) { "$loc: invalid validate_presses syntax" }
        val combo = Combo(parsePressList(parts[0]))
        assertEquals(parseValidation(parts[1]), combo.validate(), "$loc: validate_presses")
    }

    private fun handleFormatErr(
        loc: String,
        spec: String,
    ) {
        val combo = Combo(parsePressList(spec))
        assertThrows(IllegalArgumentException::class.java, { combo.format() }, "$loc: expected format_err")
    }

    private fun parsePressList(spec: String): List<ComboPress> {
        if (spec == "empty") {
            return emptyList()
        }
        return spec.split(",").map { token ->
            val fields = token.split(":")
            require(fields.size == PRESS_FIELD_COUNT) { "Malformed press spec: $token" }
            val kind =
                when (fields[1]) {
                    "c" -> ComboKeyKind.CLICK
                    "h" -> ComboKeyKind.HOLD
                    else -> error("Unknown press kind: ${fields[1]}")
                }
            ComboPress(
                keyCode = fields[0].toInt(),
                kind = kind,
                depth = fields[2].toInt(),
                withPrevious = fields[3] == "1",
            )
        }
    }

    private fun parseValidation(spec: String): ComboValidation {
        if (spec == "OK") {
            return ComboValidation(emptySet(), emptySet())
        }
        val errors = mutableSetOf<ComboValidationError>()
        val warnings = mutableSetOf<ComboValidationWarning>()
        for (token in spec.split(",")) {
            when (token) {
                "TOO_SHORT" -> errors.add(ComboValidationError.TOO_SHORT)
                "TOO_LONG" -> errors.add(ComboValidationError.TOO_LONG)
                "INVALID" -> errors.add(ComboValidationError.INVALID)
                "SAME_KEY_CLICKS" -> warnings.add(ComboValidationWarning.SAME_KEY_CLICKS)
                "SCREENSHOT" -> warnings.add(ComboValidationWarning.SCREENSHOT)
                else -> error("Unknown validation flag: $token")
            }
        }
        return ComboValidation(errors = errors, warnings = warnings)
    }

    private companion object {
        const val PARSE_ERR_PREFIX_LEN = 11
        const val PARSE_ERR_MIN_LEN = 12
        const val PRESS_FIELD_COUNT = 4
        const val CONCURRENT_ROUNDS = 100
        const val CONCURRENT_OPS = 40
        const val HUGE_REPEAT_COUNT = 50_000
        val WHITESPACE = Regex("\\s+")
    }
}
