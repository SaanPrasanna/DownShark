package downshark.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.LayoutDirection
import kotlin.coroutines.coroutineContext
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

@Stable
class Entrance { private val opened = android.os.SystemClock.uptimeMillis(); val running get() = android.os.SystemClock.uptimeMillis() - opened < 450 }

@Composable
fun rememberEntrance(key: Any? = Unit) = remember(key) { Entrance() }

@Composable
fun Modifier.reveal(entrance: Entrance, order: Int): Modifier {
    val shown = remember(entrance) { Animatable(if (entrance.running && order < 14) 0f else 1f) }
    LaunchedEffect(shown) { if (shown.value < 1f) shown.animateTo(1f, tween(380, order * 32, Motion.ease)) }
    return graphicsLayer {
        val t = shown.value
        alpha = t; translationY = (1 - t) * 36.dp.toPx(); scaleX = 0.96f + 0.04f * t; scaleY = 0.96f + 0.04f * t
    }
}

fun pageTurn(way: Int, still: Boolean = false): ContentTransform =
    (fadeIn(Motion.medium()) + slideInHorizontally(Motion.spatial()) { way * it / 5 } + scaleIn(Motion.medium(), 0.97f)) togetherWith
        if (still) fadeOut(tween(1, Motion.MEDIUM)) else fadeOut(Motion.fast()) + slideOutHorizontally(Motion.medium()) { -way * it / 10 } + scaleOut(Motion.medium(), 0.95f)

fun barTurn(way: Int): ContentTransform =
    (fadeIn(Motion.medium()) + slideInVertically(Motion.spatial()) { way * it / 2 }) togetherWith (fadeOut(Motion.fast()) + slideOutVertically(Motion.fast()) { -way * it / 2 })

@Composable
fun <T> Swap(value: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) =
    AnimatedContent(value, modifier, transitionSpec = { (fadeIn(Motion.fast()) + scaleIn(Motion.bouncy(), 0.4f)) togetherWith (fadeOut(Motion.fast()) + scaleOut(Motion.fast(), 0.4f)) using SizeTransform(clip = false) }, label = "swap") { content(it) }

@Composable
fun Rolling(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, style: TextStyle = LocalTextStyle.current) {
    val steady = style.copy(fontFeatureSettings = "tnum")
    if (text.any { it in '\u0590'..'\u1FFF' || it.isSurrogate() }) { androidx.compose.material3.Text(text, modifier, color, style = steady, maxLines = 1); return }
    Row(modifier.clearAndSetSemantics { contentDescription = text }) {
        text.forEachIndexed { i, char ->
            key(text.length - i) {
                AnimatedContent(char, transitionSpec = {
                    val way = if (targetState >= initialState) 1 else -1
                    (slideInVertically(Motion.medium()) { way * it } + fadeIn(Motion.medium())) togetherWith (slideOutVertically(Motion.medium()) { -way * it } + fadeOut(Motion.fast())) using SizeTransform(clip = true)
                }, label = "digit") { androidx.compose.material3.Text(it.toString(), color = color, style = steady, maxLines = 1, softWrap = false) }
            }
        }
    }
}

fun DrawScope.drawProgress(width: Float, tone: Color, strength: Float = 1f) {
    if (width <= 0f) return
    val rtl = layoutDirection == LayoutDirection.Rtl
    val left = if (rtl) size.width - width else 0f
    val soft = listOf(tone.copy(alpha = 0.08f * strength), tone.copy(alpha = 0.24f * strength))
    drawRect(Brush.horizontalGradient(if (rtl) soft.reversed() else soft, left, left + width), Offset(left, 0f), Size(width, size.height))
    val line = 2.5.dp.toPx()
    drawRoundRect(tone.copy(alpha = strength), Offset(left, size.height - line), Size(width, line), CornerRadius(line / 2))
}
