package io.ktor.toolchain.jib

import com.google.cloud.tools.jib.api.buildplan.AbsoluteUnixPath

/** Match the image's Unix path directly, independent of host path syntax and Unicode normalization. */
internal class FilePatternMatcher(pattern: String) {
    private val normalized = "/" + pattern.replace('\\', '/').trimStart('/')
    private val glob = if (normalized.any { it in "*?{}[]" }) compileGlob(normalized) else null
    private val literal = normalized.trimEnd('/').ifEmpty { "/" }

    fun matches(path: AbsoluteUnixPath): Boolean =
        glob?.matches(path.toString()) ?: (literal == path.toString())
}

private fun compileGlob(pattern: String): Regex {
    val result = StringBuilder()
    var inGroup = false
    var i = 0
    while (i < pattern.length) {
        when (val c = pattern[i++]) {
            '*' -> if (pattern.getOrNull(i) == '*') {
                result.append(".*")
                i++
            } else result.append("[^/]*")
            '?' -> result.append("[^/]")
            '{' -> {
                require(!inGroup) { "Nested alternatives are not supported" }
                inGroup = true
                result.append("(?:")
            }
            ',' -> result.append(if (inGroup) '|' else ',')
            '}' -> {
                result.append(if (inGroup) ')' else '}')
                inGroup = false
            }
            '[' -> {
                val end = pattern.indexOf(']', i)
                require(end > i) { "Missing or empty character class" }
                val chars = pattern.substring(i, end)
                require('/' !in chars) { "A character class cannot contain a path separator" }
                // Keep ranges, escape regex class operators, and exclude '/' even in negated classes.
                result.append("(?!/)[")
                if (chars.startsWith('!')) result.append('^')
                for (ch in chars.removePrefix("!")) {
                    if (ch in "[^&") result.append('\\')
                    result.append(ch)
                }
                result.append(']')
                i = end + 1
            }
            else -> {
                if (c in ".^$+()|]") result.append('\\')
                result.append(c)
            }
        }
    }
    require(!inGroup) { "Unclosed alternatives" }
    return Regex(result.toString(), RegexOption.DOT_MATCHES_ALL)
}
