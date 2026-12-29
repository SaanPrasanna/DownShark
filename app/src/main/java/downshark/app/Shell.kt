package downshark.app

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import downshark.engine.Status
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import downshark.engine.Category

object Bars {
    val dark @Composable get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val back @Composable get() = if (dark) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.primary
    val front @Composable get() = if (dark) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary
    val mark @Composable get() = if (dark) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary

    @Composable fun of(status: Status): Color = when (status) {
        Status.COMPLETED, Status.SEEDING -> if (dark) Color(0xFF9BCF6E) else Color(0xFF15803D)
        Status.FAILED -> if (dark) Color(0xFFF0665C) else Color(0xFFDC2626)
        Status.PAUSED -> if (dark) Color(0xFFE8956A) else Color(0xFFB45309)
        Status.QUEUED -> MaterialTheme.colorScheme.onSurfaceVariant
        Status.RUNNING, Status.FINISHING -> MaterialTheme.colorScheme.primary
    }
}

object Motion {
    const val FAST = 160
    const val MEDIUM = 260
    val ease = CubicBezierEasing(0.215f, 0.61f, 0.355f, 1f)
    fun <T> fast() = tween<T>(FAST, easing = ease)
    fun <T> medium() = tween<T>(MEDIUM, easing = ease)
    fun <T> spatial() = spring<T>(0.86f, 420f)
    fun <T> bouncy() = spring<T>(0.55f, 520f)
}

@Composable
fun Modifier.shrinkOn(source: InteractionSource, to: Float = 0.97f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) to else 1f, if (pressed) Motion.fast() else spring(0.5f, 500f), label = "press")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

@Composable
fun BarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    IconButton(onClick, Modifier.width(42.dp).shrinkOn(source, 0.85f), interactionSource = source) { Icon(icon, t(label), tint = Bars.front) }
}

@Composable
fun SidePanel(open: Boolean, atEnd: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(open, close)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val sign = if (atEnd != rtl) 1 else -1
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(open, enter = fadeIn(Motion.medium()), exit = fadeOut(Motion.fast())) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = t("Close"), onClick = close))
        }
        AnimatedVisibility(open, Modifier.align(if (atEnd) Alignment.CenterEnd else Alignment.CenterStart), enter = slideInHorizontally(spring(0.9f, 380f)) { it * sign }, exit = slideOutHorizontally(Motion.fast()) { it * sign }) {
            Surface(Modifier.fillMaxHeight().widthIn(max = 320.dp).fillMaxWidth(0.82f), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column {
                    Spacer(Modifier.fillMaxWidth().background(Bars.back).windowInsetsTopHeight(WindowInsets.statusBars))
                    Column(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)), content = content)
                }
            }
        }
    }
}

fun iconOf(c: Category): ImageVector = when (c) {
    Category.VIDEO -> Icons.Default.Movie
    Category.MUSIC -> Icons.Default.MusicNote
    Category.IMAGES -> Icons.Default.Image
    Category.DOCUMENTS -> Icons.Default.Description
    Category.ARCHIVES -> Icons.Default.FolderZip
    Category.APPS -> Icons.Default.Android
    Category.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
}

val MagnetIcon: ImageVector by lazy {
    ImageVector.Builder("Magnet", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 4f, strokeLineCap = StrokeCap.Butt) { moveTo(6f, 9f); verticalLineTo(13f); arcTo(6f, 6f, 0f, false, false, 18f, 13f); verticalLineTo(9f) }
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 4f, strokeLineCap = StrokeCap.Butt) { moveTo(6f, 3.5f); verticalLineTo(7.2f); moveTo(18f, 3.5f); verticalLineTo(7.2f) }
    }.build()
}

@Composable
fun MenuItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, trailing: (@Composable () -> Unit)? = null, action: () -> Unit) =
    androidx.compose.material3.DropdownMenuItem({ Text(label) }, action, leadingIcon = { androidx.compose.material3.Icon(icon, null) }, trailingIcon = trailing)
