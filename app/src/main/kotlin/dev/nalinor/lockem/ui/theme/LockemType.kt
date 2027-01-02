package dev.nalinor.lockem.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.nalinor.lockem.R

// The mockup draws every size with the 14 pt letter shapes.
private const val OPTICAL_SIZE = 14f

private fun inter(weight: FontWeight) =
    Font(
        R.font.inter,
        weight,
        variationSettings =
            FontVariation.Settings(weight, FontStyle.Normal, FontVariation.Setting("opsz", OPTICAL_SIZE)),
    )

private val Inter = FontFamily(inter(FontWeight.Normal), inter(FontWeight.Medium), inter(FontWeight.SemiBold))

private fun style(
    size: TextUnit,
    lineHeight: TextUnit,
    weight: FontWeight = FontWeight.Normal,
) = TextStyle(
    fontFamily = Inter,
    fontSize = size,
    lineHeight = lineHeight,
    fontWeight = weight,
    // Letters keep their true width. By default Android rounds it to whole pixels, and then lines
    // come out about 1 % longer and break earlier than in the mockup.
    textMotion = TextMotion.Animated,
    // Spare height goes half above and half below the letters, as in the mockup.
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/** Text styles. Line heights are relative, so they grow together with large text. */
object LockemType {
    /** The title of a screen. Long ones break into lines of similar length. */
    val screenTitle =
        style(24.sp, 1.2.em, FontWeight.SemiBold).copy(letterSpacing = (-0.015).em, lineBreak = LineBreak.Heading)
    val sheetTitle =
        style(20.sp, 1.2.em, FontWeight.SemiBold).copy(letterSpacing = (-0.015).em, lineBreak = LineBreak.Heading)

    /** The name of a part of a screen, such as a mode. */
    val sectionTitle = style(17.sp, 1.4.em, FontWeight.SemiBold)
    val bigRowTitle = style(16.sp, 1.3.em, FontWeight.SemiBold)
    val brand = style(16.sp, 1.4.em, FontWeight.SemiBold)

    val body = style(15.sp, 1.4.em)

    /** An error under the title of a screen. */
    val problemBody = style(15.sp, 1.4.em, FontWeight.SemiBold)
    val button = style(15.sp, 1.4.em, FontWeight.SemiBold)
    val rowTitle = style(15.sp, 1.3.em, FontWeight.Medium)
    val optionTitle = style(15.sp, 1.3.em, FontWeight.SemiBold)

    /** What was checked and what came out. */
    val value = style(15.sp, 1.3.em)
    val problemValue = style(15.sp, 1.3.em, FontWeight.SemiBold)

    val smallButton = style(14.sp, 1.4.em, FontWeight.SemiBold)
    val bullet = style(14.sp, 1.4.em)
    val segment = style(14.sp, 1.3.em, FontWeight.Medium)
    val segmentChosen = style(14.sp, 1.3.em, FontWeight.SemiBold)

    val supporting = style(13.5.sp, 1.4.em)
    val label = style(13.sp, 1.4.em)
    val action = style(13.sp, 1.4.em, FontWeight.SemiBold)

    /** The second line of a row. */
    val small = style(12.5.sp, 1.35.em)
    val tile = style(11.sp, 1.3.em)
    val tileChosen = style(11.sp, 1.3.em, FontWeight.Medium)
    val code = style(12.sp, 1.4.em).copy(fontFamily = FontFamily.Monospace)
}
