package dev.nalinor.lockem.lint

import dev.detekt.api.Config
import dev.detekt.test.assertj.assertThat
import dev.detekt.test.junit.KotlinCoreEnvironmentTest
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.KotlinEnvironmentContainer
import org.junit.jupiter.api.Test

@KotlinCoreEnvironmentTest
class HardcodedUiTextTest(
    private val env: KotlinEnvironmentContainer,
) {
    private val rule = HardcodedUiText(Config.empty)

    // Stands in for the Compose runtime: the rule only looks for the annotation.
    private val composeStub =
        """
        package androidx.compose.runtime

        annotation class Composable
        """.trimIndent()

    private val animationStub =
        """
        package androidx.compose.animation.core

        import androidx.compose.runtime.Composable

        @Composable fun animateFloatAsState(targetValue: Float, label: String) = Unit
        """.trimIndent()

    private val declarations =
        """
        import androidx.compose.animation.core.animateFloatAsState
        import androidx.compose.runtime.Composable

        @Composable fun Text(text: String) = Unit
        @Composable fun Chip(label: String) = Unit
        @Composable fun remembered(vararg keys: Any?) = Unit
        fun log(message: String) = Unit
        var contentDescription: String = ""
        """.trimIndent()

    private fun findings(body: String) =
        rule.lintWithContext(env, declarations + "\n" + body.trimIndent(), composeStub, animationStub)

    @Test
    fun `reports a literal passed to a composable`() {
        val findings =
            findings(
                """
                @Composable fun Screen() {
                    Text("Apps are locked")
                }
                """,
            )

        assertThat(findings).hasSize(1)
    }

    @Test
    fun `reports both branches of a choice passed as a named argument`() {
        val findings =
            findings(
                """
                @Composable fun Screen(locked: Boolean) {
                    Text(text = if (locked) "Unlock" else "Lock")
                }
                """,
            )

        assertThat(findings).hasSize(2)
    }

    @Test
    fun `reports words glued to values`() {
        val findings =
            findings(
                $$"""
                @Composable fun Screen(count: Int, name: String?) {
                    Text("Hidden: " + count)
                    Text("$count apps")
                    Text(name ?: "Unknown app")
                }
                """,
            )

        assertThat(findings).hasSize(3)
    }

    @Test
    fun `reports a literal label of the app's own composable`() {
        val findings =
            findings(
                """
                @Composable fun Screen() {
                    Chip(label = "New")
                }
                """,
            )

        assertThat(findings).hasSize(1)
    }

    @Test
    fun `reports a literal description for screen readers`() {
        val findings =
            findings(
                """
                fun describe() {
                    contentDescription = "Close"
                }
                """,
            )

        assertThat(findings).hasSize(1)
    }

    @Test
    fun `allows text that is not written in the call`() {
        val findings =
            findings(
                $$"""
                @Composable fun Screen(title: String, count: Int, total: Int) {
                    Text(title)
                    Text("$count/$total")
                    Text("—")
                }
                """,
            )

        assertThat(findings).isEmpty()
    }

    @Test
    fun `allows literals that never reach the screen`() {
        val findings =
            findings(
                """
                @Composable fun Screen() {
                    log("screen shown")
                    animateFloatAsState(1f, label = "alpha")
                    remembered("row")
                }
                """,
            )

        assertThat(findings).isEmpty()
    }
}
