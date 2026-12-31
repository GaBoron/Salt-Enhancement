package dev.gaboron.enhancement.library

import com.github.houbb.pinyin.constant.enums.PinyinStyleEnum
import com.github.houbb.pinyin.util.PinyinHelper
import java.util.concurrent.ConcurrentHashMap

internal class PinyinMatcher(
    private val lookupReadings: (Char) -> List<String> = ::defaultReadings,
) {
    private val cache = ConcurrentHashMap<Char, List<String>>()

    fun shouldPrefilter(query: String): Boolean = containsAsciiLetter(query)

    fun matches(text: String, query: String): Boolean {
        if (query.isBlank()) return true
        if (text.isEmpty()) return false
        if (text.contains(query, ignoreCase = true)) return true
        val normalizedQuery = query.trim().lowercase()
        if (normalizedQuery.isEmpty() || !containsAsciiLetter(normalizedQuery) || !containsCjk(text)) {
            return false
        }
        return matchPinyin(text, normalizedQuery)
    }

    private fun matchPinyin(text: String, query: String): Boolean {
        val textLen = text.length
        val queryLen = query.length
        val firstQueryChar = query[0]
        var memo: ByteArray? = null

        fun dfs(ti: Int, qi: Int): Boolean {
            if (qi == queryLen) return true
            val qc = query[qi]
            if (qc.isWhitespace()) {
                // Allow spaces in query to match whitespace/punctuation separators or act as syllable breaks.
                if (ti < textLen && isSeparator(text[ti])) {
                    if (dfs(ti + 1, qi)) return true
                    if (dfs(ti + 1, qi + 1)) return true
                }
                return dfs(ti, qi + 1)
            }
            if (ti == textLen) return false
            val table = memo ?: ByteArray((textLen + 1) * (queryLen + 1)).also { memo = it }
            val key = ti * (queryLen + 1) + qi
            val cached = table[key]
            if (cached != 0.toByte()) return cached == 1.toByte()

            val ch = text[ti]
            var matched = false
            if (isCjk(ch)) {
                if (ch.lowercaseChar() == qc && dfs(ti + 1, qi + 1)) {
                    matched = true
                } else {
                    val readings = readingsOf(ch)
                    val remaining = queryLen - qi
                    for (py in readings) {
                        if (py.isEmpty() || py[0] != qc) continue
                        if (remaining >= py.length) {
                            if (query.startsWith(py, qi) && dfs(ti + 1, qi + py.length)) {
                                matched = true
                                break
                            }
                        } else if (py.regionMatches(0, query, qi, remaining)) {
                            // Allow partial prefix match on the trailing syllable (e.g. "zhouji" -> "周杰伦").
                            matched = true
                            break
                        }
                        if (dfs(ti + 1, qi + 1)) {
                            matched = true
                            break
                        }
                    }
                }
            } else {
                if (ch.lowercaseChar() == qc && dfs(ti + 1, qi + 1)) {
                    matched = true
                } else if (ch.isWhitespace() && qi > 0 && dfs(ti + 1, qi)) {
                    // Allow skipping whitespace inside text once matching has started.
                    matched = true
                }
            }

            table[key] = if (matched) 1 else -1
            return matched
        }

        for (start in 0 until textLen) {
            val ch = text[start]
            val canStart = if (isCjk(ch)) {
                ch.lowercaseChar() == firstQueryChar || readingsOf(ch).any { it.isNotEmpty() && it[0] == firstQueryChar }
            } else {
                ch.lowercaseChar() == firstQueryChar
            }
            if (canStart && dfs(start, 0)) return true
        }
        return false
    }

    internal fun readingsOf(ch: Char): List<String> = cache.computeIfAbsent(ch, lookupReadings)

    companion object {
        fun containsAsciiLetter(text: String): Boolean {
            for (i in 0 until text.length) {
                val c = text[i]
                if (c in 'a'..'z' || c in 'A'..'Z') return true
            }
            return false
        }

        fun containsCjk(text: String): Boolean {
            for (i in 0 until text.length) {
                if (isCjk(text[i])) return true
            }
            return false
        }

        private fun isCjk(c: Char): Boolean =
            c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF'

        private fun isSeparator(c: Char): Boolean =
            !c.isLetterOrDigit() && !isCjk(c)

        private fun defaultReadings(c: Char): List<String> {
            val raw = PinyinHelper.toPinyinList(c, PinyinStyleEnum.NORMAL) ?: return emptyList()
            val result = LinkedHashSet<String>(raw.size)
            for (entry in raw) {
                val normalized = entry.trim().lowercase().replace('ü', 'v')
                if (normalized.isEmpty() || !normalized.all { it in 'a'..'z' }) continue
                result += normalized
                if ('v' in normalized) {
                    result += normalized.replace('v', 'u')
                }
            }
            return if (result.isEmpty()) emptyList() else result.toList()
        }
    }
}
