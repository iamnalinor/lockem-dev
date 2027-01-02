package dev.nalinor.lockem.lint

import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

class LockemRuleSetProvider : RuleSetProvider {
    override val ruleSetId = RuleSetId("lockem")

    override fun instance() = RuleSet(ruleSetId, listOf(::HardcodedUiText))
}
