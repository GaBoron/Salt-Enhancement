package dev.gaboron.enhancement.sidebar

import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.unpackFloat1
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal val RailWidth = 56.dp

/** Preserve the native palette, shapes and selection indicator. Only the row measurements change. */
internal class CompactStyle(val factory: Method) {
    val type = factory.returnType
    private val fields = type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
    private val constructor = type.declaredConstructors.single { it.parameterCount == 10 }
    private val rowFields = fields[1].type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
    private val row = fields[1].type.declaredConstructors.single { it.parameterCount == 12 }

    init {
        val types = fields.map { it.type }
        check(types == constructor.parameterTypes.toList() && types.first().isEnum)
        check(types.drop(2) == listOf(
            Long::class.java, Long::class.java, Long::class.java, Long::class.java,
            TextStyle::class.java, TextStyle::class.java, Shape::class.java, Boolean::class.java
        ))
        check(fields.all { it.trySetAccessible() } && constructor.trySetAccessible())
        check(rowFields.map { it.type } == row.parameterTypes.toList())
        check(row.parameterTypes.toList() == listOf(
            Float::class.java, Float::class.java, Float::class.java, Float::class.java,
            Float::class.java, Float::class.java, Long::class.java, Long::class.java,
            Float::class.java, Float::class.java, Float::class.java, Int::class.java
        ))
        check(rowFields.all { it.trySetAccessible() } && row.trySetAccessible())
    }

    fun apply(original: Any, progress: Float): Any {
        val args = fields.map { it.get(original) }.toTypedArray()
        val metrics = rowFields.map { it.get(args[1]) }.toTypedArray()
        val slot = unpackFloat1(metrics[6] as Long)
        val margin = 6f
        val inset = (RailWidth.value - slot) / 2 - margin
        // Only interpolate horizontal spacing. The icon stays centered in compact mode and
        // leaves no room for the weighted label, while the row keeps its accessible name.
        metrics[2] = margin + ((metrics[2] as Float) - margin) * progress
        metrics[4] = inset + ((metrics[4] as Float) - inset) * progress
        args[1] = row.newInstance(*metrics)
        return constructor.newInstance(*args)
    }
}
