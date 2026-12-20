package dev.gaboron.enhancement.smtc

import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import dev.gaboron.enhancement.windows.HostApplication
import java.util.Base64

/** Preserve the original type and bytes, including non-string and absent registry values. */
internal class UserIdentityRegistry(appId: String) {
    private val path = "Software\\Classes\\AppUserModelId\\" + HostApplication.checkedAppId(appId)
    private val api = Advapi32.INSTANCE

    fun read(name: String): Value? {
        val key = WinReg.HKEYByReference()
        val opened = api.RegOpenKeyEx(WinReg.HKEY_CURRENT_USER, path, 0, WinNT.KEY_QUERY_VALUE, key)
        if (opened == WinError.ERROR_FILE_NOT_FOUND) return null
        checkResult(opened)
        try {
            val type = IntByReference()
            val size = IntByReference()
            val result = api.RegQueryValueEx(key.value, name, 0, type, null as ByteArray?, size)
            if (result == WinError.ERROR_FILE_NOT_FOUND) return null
            checkResult(result)
            check(size.value in 0..65536) { "注册值过大" }
            val data = ByteArray(size.value)
            checkResult(api.RegQueryValueEx(key.value, name, 0, type, data, size))
            return Value(type.value, data.copyOf(size.value))
        } finally {
            api.RegCloseKey(key.value)
        }
    }

    fun write(name: String, value: Value?) {
        if (value != null) Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, path)
        val key = WinReg.HKEYByReference()
        val opened = api.RegOpenKeyEx(WinReg.HKEY_CURRENT_USER, path, 0, WinNT.KEY_SET_VALUE, key)
        if (opened == WinError.ERROR_FILE_NOT_FOUND && value == null) return
        checkResult(opened)
        try {
            if (value == null) {
                val result = api.RegDeleteValue(key.value, name)
                if (result != WinError.ERROR_FILE_NOT_FOUND) checkResult(result)
            } else {
                checkResult(api.RegSetValueEx(key.value, name, 0, value.type, value.data, value.data.size))
            }
        } finally {
            api.RegCloseKey(key.value)
        }
    }

    private fun checkResult(result: Int) {
        check(result == WinError.ERROR_SUCCESS) { "Windows 注册表错误 $result" }
    }

    class Value(val type: Int, val data: ByteArray) {
        fun encode() = "$type:" + Base64.getEncoder().encodeToString(data)

        companion object {
            fun text(text: String) = Value(WinNT.REG_SZ, (text + '\u0000').toByteArray(Charsets.UTF_16LE))
            fun decode(encoded: String): Value? {
                if (encoded == "absent") return null
                val (type, data) = encoded.split(':', limit = 2)
                return Value(type.toInt(), Base64.getDecoder().decode(data))
            }
        }
    }

    companion object {
        fun same(left: Value?, right: Value?) = left?.type == right?.type && left?.data.contentEquals(right?.data)
    }
}
