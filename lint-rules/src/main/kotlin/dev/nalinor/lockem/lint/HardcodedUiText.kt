package dev.nalinor.lockem.lint

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtWhenExpression

private val COMPOSABLE = ClassId.fromString("androidx/compose/runtime/Composable")
private val TEXT_TYPES = setOf(ClassId.fromString("kotlin/String"), ClassId.fromString("kotlin/CharSequence"))

// Their `label` names an animation in Android Studio and is never shown.
private const val ANIMATION_PACKAGE = "androidx.compose.animation"

// Semantics that screen readers speak.
private val SPOKEN_PROPERTIES = setOf("contentDescription", "stateDescription", "paneTitle")

/**
 * Reports text written in code where the screen should read it from a string resource: words passed
 * to a composable or assigned to a spoken property. Text that arrives through a variable is not seen.
 */
class HardcodedUiText(
    config: Config,
) : Rule(config, "Text on screen comes from string resources."),
    RequiresAnalysisApi {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        textArguments(expression).forEach(::reportWords)
    }

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (expression.operationToken != KtTokens.EQ) return
        val target = expression.left
        val property = if (target is KtQualifiedExpression) target.selectorExpression else target
        if ((property as? KtNameReferenceExpression)?.getReferencedName() in SPOKEN_PROPERTIES) {
            reportWords(expression.right)
        }
    }

    /** The arguments a composable takes as text. */
    private fun textArguments(call: KtCallExpression): List<KtExpression> =
        analyze(call) {
            val resolved = call.resolveToCall()?.singleFunctionCallOrNull() ?: return emptyList()
            val function = resolved.symbol
            if (function.annotations.none { it.classId == COMPOSABLE }) return emptyList()
            val packageName =
                function.callableId
                    ?.packageName
                    ?.asString()
                    .orEmpty()
            val animation = packageName.startsWith(ANIMATION_PACKAGE)
            resolved.valueArgumentMapping
                .filterValues { it.returnType.classId in TEXT_TYPES && !(animation && it.name.asString() == "label") }
                .keys
                .toList()
        }

    private fun reportWords(expression: KtExpression?) {
        words(expression).forEach {
            report(Finding(Entity.from(it), "Move ${it.text} to a string resource."))
        }
    }

    /** The literals with words that can become the value of [expression]. */
    private fun words(expression: KtExpression?): List<KtStringTemplateExpression> =
        when (expression) {
            is KtStringTemplateExpression -> wordsInTemplate(expression)
            is KtParenthesizedExpression -> words(expression.expression)
            is KtQualifiedExpression -> words(expression.receiverExpression)
            is KtBinaryExpression -> wordsInJoin(expression)
            is KtIfExpression -> words(expression.then) + words(expression.`else`)
            is KtWhenExpression -> expression.entries.flatMap { words(it.expression) }
            is KtBlockExpression -> words(expression.statements.lastOrNull())
            else -> emptyList()
        }

    private fun wordsInTemplate(template: KtStringTemplateExpression): List<KtStringTemplateExpression> {
        val written = template.entries.filterIsInstance<KtLiteralStringTemplateEntry>()
        return if (written.any { entry -> entry.text.any(Char::isLetter) }) {
            listOf(template)
        } else {
            template.entries.filterIsInstance<KtStringTemplateEntryWithExpression>().flatMap { words(it.expression) }
        }
    }

    private fun wordsInJoin(join: KtBinaryExpression): List<KtStringTemplateExpression> =
        if (join.operationToken == KtTokens.PLUS || join.operationToken == KtTokens.ELVIS) {
            words(join.left) + words(join.right)
        } else {
            emptyList()
        }
}
