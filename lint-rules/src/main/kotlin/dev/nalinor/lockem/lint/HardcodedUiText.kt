package dev.nalinor.lockem.lint

import dev.detekt.api.Config
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule

/** Reports text written in code where the screen should read it from a string resource. */
class HardcodedUiText(
    config: Config,
) : Rule(config, "Text on screen comes from string resources."),
    RequiresAnalysisApi
