package dev.gaboron.enhancement.sidebar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

internal fun lineIconEffect(color: Color, density: Float): RenderEffect =
    RuntimeShaderBuilder(outline).use { builder ->
        builder.uniform("ink", color.red, color.green, color.blue, color.alpha)
        builder.uniform("radius", 1.25f * density)
        ImageFilter.makeRuntimeShader(builder, "icon", null).asComposeRenderEffect()
    }

// Sample the composited icon, including any vector paths, bitmaps and custom drawing.
// Keep the stroke inside the silhouette. At internal edges use the positive channel
// difference so a bright mark on a dark tile stays a single stroke. Weight by both
// alphas to reject transparent pixels and smooth out low-contrast gradients.
private val outline by lazy {
    RuntimeEffect.makeForShader(
        """
        uniform shader icon;
        uniform half4 ink;
        uniform float radius;

        half edge(half4 a, half4 b) {
            half3 delta = a.rgb * b.a - b.rgb * a.a;
            half contrast = max(delta.r, max(delta.g, delta.b));
            return max(max(a.a - b.a, 0.0), a.a * smoothstep(0.20, 0.60, contrast));
        }

        half4 main(float2 p) {
            half4 c = icon.eval(p);
            float2 x = float2(radius, 0);
            float2 y = x.yx;
            float2 d = float2(radius * 0.7071);
            float2 e = float2(d.x, -d.y);
            half line = max(edge(c, icon.eval(p - x)), edge(c, icon.eval(p + x)));
            line = max(line, max(edge(c, icon.eval(p - y)), edge(c, icon.eval(p + y))));
            line = max(line, max(edge(c, icon.eval(p - d)), edge(c, icon.eval(p + d))));
            line = max(line, max(edge(c, icon.eval(p - e)), edge(c, icon.eval(p + e))));
            return half4(ink.rgb, 1) * (ink.a * line);
        }
        """.trimIndent()
    )
}
