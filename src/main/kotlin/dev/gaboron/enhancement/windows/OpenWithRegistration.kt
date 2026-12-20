package dev.gaboron.enhancement.windows

import com.sun.jna.platform.win32.Advapi32Util as Registry
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import java.nio.file.Path

/** A private ProgID lets us advertise a player without changing any extension's default or UserChoice. */
internal class OpenWithRegistration(private val progId: String = "GaBoron.SaltEnhancement.Audio") {
    private val root = "Software\\Classes\\$progId"
    private val owner = Value(root, "SaltEnhancement")
    private val shell = ShellChanges

    fun install(executable: Path, extensions: Set<String>) {
        require(executable.isAbsolute && extensions.isNotEmpty())
        update(entries(executable.toString(), extensions))
    }

    fun revoke() = update(emptyMap())

    private fun entries(executable: String, extensions: Set<String>): Map<Value, String> = buildMap {
        // Windows paths cannot contain '|'. Keep the previous installation path and exact extensions
        // together so moving a Steam library or changing format support can retire the old entries.
        require(executable.isNotBlank() && '|' !in executable && '"' !in executable)
        put(owner, executable + "|" + extensions.sorted().joinToString("|"))
        put(Value(root), "Salt Player Audio")
        put(Value("$root\\Application", "ApplicationName"), PLAYER_NAME)
        put(Value("$root\\DefaultIcon"), "\"$executable\",0")
        put(Value("$root\\shell\\open\\command"), "\"$executable\" \"%1\"")
        for (extension in extensions) {
            require(extension.matches(Regex("[a-z0-9]+")))
            put(Value("Software\\Classes\\.$extension\\OpenWithProgids", progId), "")
        }
    }

    private fun installed(): Map<Value, String> {
        val record = owner.read() ?: return emptyMap()
        val parts = record.split('|')
        check(parts.size > 1)
        val previous = entries(parts.first(), parts.drop(1).toSet())
        check(previous[owner] == record) { "打开方式注册记录不完整" }
        return previous
    }

    private fun update(wanted: Map<Value, String>) {
        val previous = installed()
        if (previous.isEmpty()) {
            if (wanted.isEmpty()) return
            check(!Registry.registryKeyExists(HKEY_CURRENT_USER, root)) { "打开方式标识已被占用" }
        }

        // Check for foreign edits before writing anything. On removal leave those edits untouched.
        val changes = mutableListOf<Change>()
        for (value in previous.keys + wanted.keys) {
            val change = Change(value, value.read(), wanted[value])
            if (change.before != null && change.before != previous[value]) {
                check(change.after == null) { "打开方式注册值已被其他程序修改" }
                continue
            }
            if (change.before != change.after) changes += change
        }
        if (changes.isEmpty()) return
        if (wanted.isEmpty()) changes.reverse() // Unpublish extensions before removing the command.
        var applied = 0
        try {
            for (change in changes) {
                change.value.write(change.after)
                applied++
            }
            shell.associations()
        } catch (failure: Throwable) {
            for (i in applied - 1 downTo 0) {
                val change = changes[i]
                runCatching {
                    if (change.value.read() == change.after) change.value.write(change.before)
                }.onFailure(failure::addSuppressed)
            }
            if (previous.isEmpty()) runCatching(::removeEmptyKeys).onFailure(failure::addSuppressed)
            throw failure
        }
        if (wanted.isEmpty()) removeEmptyKeys()
    }

    // Never delete shared extension keys or recursively remove a tree that might contain other data.
    private fun removeEmptyKeys() {
        for (suffix in listOf("\\shell\\open\\command", "\\shell\\open", "\\shell", "\\DefaultIcon", "\\Application", "")) {
            val key = root + suffix
            if (Registry.registryKeyExists(HKEY_CURRENT_USER, key) &&
                Registry.registryGetKeys(HKEY_CURRENT_USER, key).isEmpty() &&
                Registry.registryGetValues(HKEY_CURRENT_USER, key).isEmpty()) {
                Registry.registryDeleteKey(HKEY_CURRENT_USER, key)
            }
        }
    }

    private data class Change(val value: Value, val before: String?, val after: String?)

    private data class Value(val key: String, val name: String = "") {
        fun read(): String? = if (Registry.registryValueExists(HKEY_CURRENT_USER, key, name)) {
            Registry.registryGetStringValue(HKEY_CURRENT_USER, key, name)
        } else null

        fun write(text: String?) {
            if (text == null) {
                Registry.registryDeleteValue(HKEY_CURRENT_USER, key, name)
            } else {
                Registry.registryCreateKey(HKEY_CURRENT_USER, key)
                Registry.registrySetStringValue(HKEY_CURRENT_USER, key, name, text)
            }
        }
    }
}
