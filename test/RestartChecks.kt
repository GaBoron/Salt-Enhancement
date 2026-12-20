package dev.gaboron.enhancement.smtc

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.WorkshopApi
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
    lookup.invoke(instance, RestartPrompt.OWNER, RestartPrompt.METHOD, RestartPrompt.CALLER, emptyList<String>())
}

@OptIn(ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)
fun main() {
    checkHook()
    RestartPrompt.relaunchAction() // Resolve only. Never launch another player in this test.
    println("Workshop dialog hook and SPW relaunch entry resolved")

    var calls = 0
    fun exercise(button: String, fail: Boolean = false) {
        val prompt = RestartPrompt {
            calls++
            if (fail) error("Simulated relaunch failure")
        }
        val scene = ImageComposeScene(800, 600) { SaltTheme { prompt.Dialog() } }
        var frame = 0L
        fun settle() = repeat(15) { scene.render(frame++ * 32_000_000L).close() }
        fun click(label: String) {
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            val buttonNode = nodes.single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }
            check(buttonNode.config[SemanticsActions.OnClick].action!!.invoke())
            settle()
        }
        try {
            val before = calls
            settle()
            check(calls == before)
            click(button)
            if (fail) click("知道了")
            prompt.confirm()
            check(calls == before + if (button == "立即重启") 1 else 0)
        } finally {
            prompt.close()
            scene.close()
        }
    }
    exercise("稍后")
    exercise("立即重启")
    exercise("立即重启", fail = true)
    val cancelled = RestartPrompt { calls++ }
    cancelled.close()
    cancelled.confirm()
    check(calls == 2)
    println("SaltUI dismissal, confirmation, failure and cancellation passed")
}
