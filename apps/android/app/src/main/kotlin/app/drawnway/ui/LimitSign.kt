package app.drawnway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.drawnway.UiState
import app.drawnway.core.SignStyle
import app.drawnway.core.signStyle

private val ROUND_SIZE = 52.dp
private val ROUND_RING = 5.dp
private val PLATE_WIDTH = 46.dp
private val PLATE_HEIGHT = 58.dp
private val PLATE_CORNER = 6.dp
private val PLATE_BORDER = 2.5.dp
private val PLATE_MARGIN = 3.dp
private val LIMIT_DIGITS = 20.dp
private val ESTIMATE_DIGITS = 16.dp
private val RING_DASH = 7.dp
private val RING_GAP = 4.dp

/** The red of a speed limit sign, the same on a light map and a dark one. */
private val SIGN_RED = Color(0xFFC62828)

/** The signs to draw where the trip does not tell the country of its road. */
internal val LocalSignStyle = staticCompositionLocalOf { SignStyle.VIENNA }

/** What the road says wins over what stands beside the route, and that over the country of the phone. */
internal fun signStyleShown(
    road: SignStyle?,
    marks: SignStyle?,
    phone: SignStyle?,
): SignStyle = road ?: marks ?: phone ?: SignStyle.VIENNA

@Composable
internal fun providedSignStyle(state: UiState): ProvidedValue<SignStyle> {
    val country = state.preferences.country
    val phone = remember(country) { signStyle(country) }
    return LocalSignStyle provides signStyleShown(null, state.roadMarks?.signStyle, phone)
}

/**
 * A speed limit as the road shows it: the number in a red ring, or on a white plate with a black
 * border where the country signs it so, dashed for an estimate. Like the speed readout it is a
 * gauge of a fixed size, so its digits do not grow with the font setting.
 */
@Composable
internal fun LimitSign(
    number: String,
    estimated: Boolean = false,
    spoken: String? = null,
    /** The signs of the road driven. Null where the trip does not tell them. */
    road: SignStyle? = null,
) {
    val digits = with(LocalDensity.current) { (if (estimated) ESTIMATE_DIGITS else LIMIT_DIGITS).toSp() }
    val shape =
        when (road ?: LocalSignStyle.current) {
            SignStyle.VIENNA -> roundSign(estimated)
            SignStyle.MUTCD -> plateSign(estimated)
        }
    val said = if (spoken == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = spoken }
    Box(contentAlignment = Alignment.Center, modifier = said.then(shape)) {
        Text(number, color = Color.Black, fontSize = digits, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

private fun roundSign(estimated: Boolean): Modifier {
    val ring =
        if (estimated) {
            Modifier.drawBehind {
                val width = ROUND_RING.toPx()
                val dashes = PathEffect.dashPathEffect(floatArrayOf(RING_DASH.toPx(), RING_GAP.toPx()))
                drawCircle(SIGN_RED, radius = (size.minDimension - width) / 2, style = Stroke(width, pathEffect = dashes))
            }
        } else {
            Modifier.border(ROUND_RING, SIGN_RED, CircleShape)
        }
    return Modifier.size(ROUND_SIZE).background(Color.White, CircleShape).then(ring)
}

private fun plateSign(estimated: Boolean): Modifier =
    Modifier
        .size(PLATE_WIDTH, PLATE_HEIGHT)
        .background(Color.White, RoundedCornerShape(PLATE_CORNER))
        .drawBehind {
            val width = PLATE_BORDER.toPx()
            // A white edge stays outside the border, so the sign keeps its shape on a dark map.
            val inset = PLATE_MARGIN.toPx()
            val dashes = PathEffect.dashPathEffect(floatArrayOf(RING_DASH.toPx(), RING_GAP.toPx())).takeIf { estimated }
            drawRoundRect(
                Color.Black,
                topLeft = Offset(inset, inset),
                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                cornerRadius = CornerRadius(PLATE_CORNER.toPx() - width),
                style = Stroke(width, pathEffect = dashes),
            )
        }
