package dev.gaboron.enhancement.smtc

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.AppDialog
import java.net.JarURLConnection

private fun checkHook() {
    val api = WorkshopApi::class.java
    val types = listOf(String::class.java, String::class.java, String::class.java, List::class.java)
    val source = api.getResource("WorkshopApi.class")!!.openConnection() as JarURLConnection
    source.useCaches = false
    val resolver = source.jarFile.use { jar ->
        jar.entries().asSequence().map { it.name }
            .filter { it.startsWith("com/xuncorp/voxzen/workshop/hooks/") && it.endsWith(".class") && '$' !in it }
            .map { api.classLoader.loadClass(it.removeSuffix(".class").replace('/', '.')) }
            .single { type -> type.methods.any { it.parameterTypes.toList() == types } }
    }
    val instance = resolver.fields.single { it.type == resolver }.get(null)
    val lookup = resolver.declaredMethods.single { it.parameterTypes.toList() == types }
    lookup.invoke(instance, AppDialog.OWNER, AppDialog.METHOD, AppDialog.CALLER, emptyList<String>())
}

@OptIn(ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
fun main() {
    checkSmtcLyrics()
    checkHook()
    val prompt = RestartPrompt()
    val scene = ImageComposeScene(800, 600) { SaltTheme { prompt.Dialog() } }
    var frame = 0L
    fun settle() = repeat(15) { scene.render(frame++ * 32_000_000L).close() }
    fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    fun labels() = nodes().flatMap { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }
    try {
        settle()
        check(labels().any { "完全退出椒盐" in it && "Steam" in it })
        val actions = nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        val acknowledge = actions.single { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "知道了" } == true
        }
        check(labels().none { "立即重启" in it })
        check(acknowledge.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
        check(labels().isEmpty()) { "The notice should stay dismissed after acknowledgment" }
    } finally {
        prompt.close()
        scene.close()
    }
    println("Workshop hook and SaltUI manual restart notice passed")
}
