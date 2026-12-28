package downshark.app

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

object Palette {
    private val bases = linkedMapOf("Blue" to 0xFF2F5FB3, "Teal" to 0xFF00796B, "Green" to 0xFF3E7D32, "Orange" to 0xFFB5560B, "Red" to 0xFFB3363A, "Pink" to 0xFFA83A72, "Purple" to 0xFF5E35B1, "Grey" to 0xFF55606B)
    val names = listOf(MAIN to "Blue and gold", "" to "Automatic") + bases.keys.map { it to it }

    const val MAIN = "Main"

    private val blue = lightColorScheme(
        primary = Color(0xFF1E40AF), onPrimary = Color.White, primaryContainer = Color(0xFFDCE5FB), onPrimaryContainer = Color(0xFF172E6E),
        secondary = Color(0xFF334155), onSecondary = Color.White, secondaryContainer = Color(0xFFDCE5FB), onSecondaryContainer = Color(0xFF172E6E),
        tertiary = Color(0xFF1E3A8A), onTertiary = Color.White, error = Color(0xFFDC2626), onError = Color.White,
        background = Color(0xFFF5F7FA), onBackground = Color(0xFF0F172A), surface = Color(0xFFF5F7FA), onSurface = Color(0xFF0F172A), surfaceTint = Color(0xFF1E40AF),
        surfaceVariant = Color(0xFFE2E8F0), onSurfaceVariant = Color(0xFF475569), outline = Color(0xFF64748B), outlineVariant = Color(0xFFE2E8F0),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE2E8F0),
        inverseSurface = Color(0xFF0F172A), inverseOnSurface = Color.White, inversePrimary = Color(0xFF9DB4F5),
    )

    private val charcoal = darkColorScheme(
        primary = Color(0xFFE0A845), onPrimary = Color(0xFF1A1405), primaryContainer = Color(0xFF453717), onPrimaryContainer = Color(0xFFF6DDA8),
        secondary = Color(0xFFB9B7B2), onSecondary = Color(0xFF1F1F1F), secondaryContainer = Color(0xFF453717), onSecondaryContainer = Color(0xFFF6DDA8),
        tertiary = Color(0xFFF0BD62), onTertiary = Color(0xFF1A1405), error = Color(0xFFF0665C), onError = Color(0xFF240705),
        background = Color(0xFF161616), onBackground = Color(0xFFECEBE8), surface = Color(0xFF161616), onSurface = Color(0xFFECEBE8), surfaceTint = Color(0xFFE0A845),
        surfaceVariant = Color(0xFF2A2A29), onSurfaceVariant = Color(0xFFB9B7B2), outline = Color(0xFF8B8984), outlineVariant = Color(0xFF2C2C2B),
        surfaceContainerLowest = Color(0xFF111111), surfaceContainerLow = Color(0xFF1B1B1B), surfaceContainer = Color(0xFF1F1F1F), surfaceContainerHigh = Color(0xFF262625), surfaceContainerHighest = Color(0xFF3A3A38),
        inverseSurface = Color(0xFFECEBE8), inverseOnSurface = Color(0xFF1F1F1F), inversePrimary = Color(0xFF7A5A1C),
    )

    fun scheme(context: Context, accent: String, dark: Boolean, black: Boolean): ColorScheme {
        val base = bases[accent]?.let { Color(it) }
        val scheme = when {
            accent == MAIN -> if (dark) charcoal else blue
            base == null && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            else -> custom(base ?: Color(bases.getValue("Blue")), dark)
        }
        if (!black) return scheme
        val low = lerp(Color.Black, scheme.surfaceContainerHigh, 0.5f)
        return scheme.copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = low, surfaceContainer = low, surfaceDim = Color.Black)
    }

    private fun custom(c: Color, dark: Boolean): ColorScheme {
        fun mix(other: Color, amount: Float) = lerp(c, other, amount)
        return if (dark) {
            val surface = lerp(Color(0xFF121316), c, 0.05f)
            fun raised(amount: Float) = lerp(surface, mix(Color.White, 0.7f), amount)
            darkColorScheme(
                primary = mix(Color.White, 0.55f), onPrimary = mix(Color.Black, 0.65f), primaryContainer = mix(Color.Black, 0.35f), onPrimaryContainer = mix(Color.White, 0.85f),
                secondary = mix(Color(0xFFD0D0D0), 0.65f), onSecondary = mix(Color.Black, 0.7f), secondaryContainer = lerp(surface, c, 0.45f), onSecondaryContainer = mix(Color.White, 0.85f),
                tertiary = mix(Color.White, 0.6f), onTertiary = mix(Color.Black, 0.65f), background = surface, surface = surface, surfaceTint = c,
                surfaceContainerLowest = lerp(surface, Color.Black, 0.3f), surfaceContainerLow = raised(0.04f), surfaceContainer = raised(0.06f), surfaceContainerHigh = raised(0.1f), surfaceContainerHighest = raised(0.14f), surfaceVariant = raised(0.18f),
            )
        } else {
            val surface = mix(Color.White, 0.97f)
            lightColorScheme(
                primary = c, onPrimary = Color.White, primaryContainer = mix(Color.White, 0.8f), onPrimaryContainer = mix(Color.Black, 0.6f),
                secondary = mix(Color(0xFF606060), 0.55f), onSecondary = Color.White, secondaryContainer = mix(Color.White, 0.82f), onSecondaryContainer = mix(Color.Black, 0.6f),
                tertiary = mix(Color.Black, 0.2f), background = surface, surface = surface, surfaceTint = c,
                surfaceContainerLowest = Color.White, surfaceContainerLow = mix(Color.White, 0.95f), surfaceContainer = mix(Color.White, 0.93f), surfaceContainerHigh = mix(Color.White, 0.91f), surfaceContainerHighest = mix(Color.White, 0.89f), surfaceVariant = mix(Color.White, 0.87f),
            )
        }
    }
}
