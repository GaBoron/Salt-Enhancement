package dev.gaboron.enhancement.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidthIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.SaltTheme
import java.lang.reflect.Method

// SPW reserves 48 dp for the app icon before the Windows title bar toggle.
internal val RailWidth = 48.dp

// A desktop row has two 16 dp margins, two 6 dp insets and a 28 dp icon slot.
// Keep the slot intact and let the weighted text measure to zero. Compose centers
// the minimum-width row inside the rail, clipping only its excess outer margins.
internal val IconRowWidth = (2 * (16 + 6) + 28).dp

@Composable
internal fun Modifier.pinnedSidebar(width: Dp, titleHeight: Dp): Modifier =
    width(width)
        .fillMaxHeight()
        .clipToBounds()
        .background(SaltTheme.colors.text.copy(alpha = 0.045f))
        .padding(top = titleHeight)
        .requiredWidthIn(min = IconRowWidth)

// Skia can still paint the first glyph when the native label measures to zero width.
// Change only the two label styles. Icons use the same foreground colors as the labels.
internal class CompactStyle(factory: Method) {
    private val type = factory.returnType
    private val fields = type.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
    private val constructor = type.declaredConstructors.single { constructor ->
        constructor.parameterTypes.toList() == fields.map { it.type }
    }

    init {
        check(fields.count { it.type == TextStyle::class.java } == 2)
        check(fields.all { it.trySetAccessible() } && constructor.trySetAccessible())
    }

    fun iconsOnly(original: Any): Any {
        val values = fields.map { field ->
            val value = field.get(original)
            if (value is TextStyle) value.copy(fontSize = 0.sp, letterSpacing = 0.sp) else value
        }
        return constructor.newInstance(*values.toTypedArray())
    }
}
