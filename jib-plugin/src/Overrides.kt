package io.ktor.toolchain.jib

/**
 * Parsed and validated CI overrides supplied via the single `JIB_OVERRIDES` environment variable.
 */
data class JibOverrides(
    val toImage: String? = null,
    val toTags: List<String>? = null,
    val fromImage: String? = null,
    val fromJavaVersion: Int? = null,
    val fromPlatforms: List<Pair<String, String>>? = null,
    val allowInsecureRegistries: Boolean? = null,
    val applicationJvmFlags: List<String>? = null,
)

/**
 * Reads and snapshots `JIB_OVERRIDES` once from the process environment.
 * Absent (`null`) returns `null`. Present but blank, invalid JSON, non-object, or containing null values fails.
 */
fun parseJibOverrides(getenv: (String) -> String? = System::getenv): JibOverrides? {
    val raw = getenv("JIB_OVERRIDES") ?: return null
    require(raw.isNotBlank()) { "JIB_OVERRIDES is present but blank" }
    return parseJibOverridesJson(raw)
}

/**
 * Parses a JSON object string into [JibOverrides], rejecting unsupported fields, malformed types, and nulls.
 */
fun parseJibOverridesJson(json: String): JibOverrides {
    require(json.isNotBlank()) { "JIB_OVERRIDES is present but blank" }
    val root = SimpleJsonParser(json).parse()
    val obj = root as? JsonMap ?: throw IllegalArgumentException("JIB_OVERRIDES must be a JSON object, but was ${root.typeName}")

    var toImage: String? = null
    var toTags: List<String>? = null
    var fromImage: String? = null
    var fromJavaVersion: Int? = null
    var fromPlatforms: List<Pair<String, String>>? = null
    var allowInsecureRegistries: Boolean? = null
    var applicationJvmFlags: List<String>? = null

    for ((key, value) in obj.entries) {
        when (key) {
            "to" -> {
                val toObj = value as? JsonMap ?: throw IllegalArgumentException("JIB_OVERRIDES 'to' must be an object, but was ${value.typeName}")
                for ((toKey, toVal) in toObj.entries) {
                    when (toKey) {
                        "image" -> {
                            val img = toVal as? JsonString ?: throw IllegalArgumentException("JIB_OVERRIDES 'to.image' must be a string, but was ${toVal.typeName}")
                            require(img.value.isNotBlank()) { "JIB_OVERRIDES 'to.image' cannot be blank" }
                            require('@' !in img.value) {
                                "'${img.value}' has a digest, but a target's digest is only known after the build. Use a tag, e.g. '${img.value.substringBefore('@')}:1.0.0'."
                            }
                            toImage = img.value
                        }
                        "tags" -> {
                            val tagsList = toVal as? JsonList ?: throw IllegalArgumentException("JIB_OVERRIDES 'to.tags' must be a list of strings, but was ${toVal.typeName}")
                            toTags = tagsList.elements.map { elem ->
                                val tagStr = elem as? JsonString ?: throw IllegalArgumentException("JIB_OVERRIDES 'to.tags' elements must be strings, but found ${elem.typeName}")
                                require(tagStr.value.isNotBlank()) { "JIB_OVERRIDES 'to.tags' cannot contain blank tags" }
                                tagStr.value
                            }
                        }
                        else -> throw IllegalArgumentException("Unknown or unsupported field in JIB_OVERRIDES: 'to.$toKey'")
                    }
                }
            }
            "from" -> {
                val fromObj = value as? JsonMap ?: throw IllegalArgumentException("JIB_OVERRIDES 'from' must be an object, but was ${value.typeName}")
                for ((fromKey, fromVal) in fromObj.entries) {
                    when (fromKey) {
                        "image" -> {
                            val img = fromVal as? JsonString ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.image' must be a string, but was ${fromVal.typeName}")
                            require(img.value.isNotBlank()) { "JIB_OVERRIDES 'from.image' cannot be blank" }
                            fromImage = img.value
                        }
                        "javaVersion" -> {
                            val num = fromVal as? JsonNumber ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.javaVersion' must be a positive integer, but was ${fromVal.typeName}")
                            val intVal = num.value.toIntOrNull() ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.javaVersion' must be an integer, but was '${num.value}'")
                            require(intVal > 0) { "JIB_OVERRIDES 'from.javaVersion' must be positive, but was $intVal" }
                            fromJavaVersion = intVal
                        }
                        "platforms" -> {
                            val platformsList = fromVal as? JsonList ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.platforms' must be a list of platform objects, but was ${fromVal.typeName}")
                            fromPlatforms = platformsList.elements.map { elem ->
                                val platObj = elem as? JsonMap ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.platforms' elements must be objects, but found ${elem.typeName}")
                                var os = "linux"
                                var arch = "amd64"
                                for ((pKey, pVal) in platObj.entries) {
                                    when (pKey) {
                                        "os" -> {
                                            val osStr = pVal as? JsonString ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.platforms.os' must be a string, but was ${pVal.typeName}")
                                            require(osStr.value.isNotBlank()) { "JIB_OVERRIDES platform 'os' cannot be blank" }
                                            os = osStr.value
                                        }
                                        "architecture" -> {
                                            val archStr = pVal as? JsonString ?: throw IllegalArgumentException("JIB_OVERRIDES 'from.platforms.architecture' must be a string, but was ${pVal.typeName}")
                                            require(archStr.value.isNotBlank()) { "JIB_OVERRIDES platform 'architecture' cannot be blank" }
                                            arch = archStr.value
                                        }
                                        else -> throw IllegalArgumentException("Unknown or unsupported field in JIB_OVERRIDES platform: 'from.platforms.$pKey'")
                                    }
                                }
                                os to arch
                            }
                        }
                        else -> throw IllegalArgumentException("Unknown or unsupported field in JIB_OVERRIDES: 'from.$fromKey'")
                    }
                }
            }
            "application" -> {
                val appObj = value as? JsonMap ?: throw IllegalArgumentException("JIB_OVERRIDES 'application' must be an object, but was ${value.typeName}")
                for ((appKey, appVal) in appObj.entries) {
                    when (appKey) {
                        "jvmFlags" -> {
                            val flagsList = appVal as? JsonList ?: throw IllegalArgumentException("JIB_OVERRIDES 'application.jvmFlags' must be a list of strings, but was ${appVal.typeName}")
                            applicationJvmFlags = flagsList.elements.map { elem ->
                                val flagStr = elem as? JsonString ?: throw IllegalArgumentException("JIB_OVERRIDES 'application.jvmFlags' elements must be strings, but found ${elem.typeName}")
                                flagStr.value
                            }
                        }
                        else -> throw IllegalArgumentException("Unknown or unsupported field in JIB_OVERRIDES: 'application.$appKey'")
                    }
                }
            }
            "allowInsecureRegistries" -> {
                val boolVal = value as? JsonBoolean ?: throw IllegalArgumentException("JIB_OVERRIDES 'allowInsecureRegistries' must be a boolean, but was ${value.typeName}")
                allowInsecureRegistries = boolVal.value
            }
            else -> throw IllegalArgumentException("Unknown or unsupported field in JIB_OVERRIDES: '$key'")
        }
    }

    return JibOverrides(
        toImage = toImage,
        toTags = toTags,
        fromImage = fromImage,
        fromJavaVersion = fromJavaVersion,
        fromPlatforms = fromPlatforms,
        allowInsecureRegistries = allowInsecureRegistries,
        applicationJvmFlags = applicationJvmFlags,
    )
}

// Minimal, zero-dependency recursive descent JSON parser with strict type and null checks

internal sealed interface JsonValue {
    val typeName: String
}

internal data class JsonString(val value: String) : JsonValue {
    override val typeName: String get() = "string"
}

internal data class JsonNumber(val value: String) : JsonValue {
    override val typeName: String get() = "number"
}

internal data class JsonBoolean(val value: Boolean) : JsonValue {
    override val typeName: String get() = "boolean"
}

internal data object JsonNull : JsonValue {
    override val typeName: String get() = "null"
}

internal data class JsonList(val elements: List<JsonValue>) : JsonValue {
    override val typeName: String get() = "array"
}

internal data class JsonMap(val entries: Map<String, JsonValue>) : JsonValue {
    override val typeName: String get() = "object"
}

internal class SimpleJsonParser(private val src: String) {
    private var pos = 0

    fun parse(): JsonValue {
        skipWhitespace()
        val result = parseValue()
        skipWhitespace()
        if (pos < src.length) {
            throw IllegalArgumentException("Unexpected trailing character '${src[pos]}' at position $pos in JSON")
        }
        return result
    }

    private fun parseValue(): JsonValue {
        skipWhitespace()
        if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON input")
        return when (val ch = src[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't', 'f' -> parseBoolean()
            'n' -> parseNull()
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("Unexpected character '$ch' at position $pos in JSON")
        }
    }

    private fun parseObject(): JsonMap {
        expect('{')
        skipWhitespace()
        val map = mutableMapOf<String, JsonValue>()
        if (pos < src.length && src[pos] == '}') {
            pos++
            return JsonMap(map)
        }
        while (pos < src.length) {
            skipWhitespace()
            if (pos >= src.length || src[pos] != '"') {
                throw IllegalArgumentException("Expected string key in object at position $pos")
            }
            val key = parseString().value
            skipWhitespace()
            expect(':')
            skipWhitespace()
            val value = parseValue()
            if (value is JsonNull) {
                throw IllegalArgumentException("Null values are not allowed in JIB_OVERRIDES: '$key'")
            }
            map[key] = value
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return JsonMap(map)
            }
            expect(',')
        }
        throw IllegalArgumentException("Unterminated object in JSON")
    }

    private fun parseArray(): JsonList {
        expect('[')
        skipWhitespace()
        val list = mutableListOf<JsonValue>()
        if (pos < src.length && src[pos] == ']') {
            pos++
            return JsonList(list)
        }
        while (pos < src.length) {
            skipWhitespace()
            val value = parseValue()
            if (value is JsonNull) {
                throw IllegalArgumentException("Null values are not allowed in JIB_OVERRIDES list")
            }
            list.add(value)
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return JsonList(list)
            }
            expect(',')
        }
        throw IllegalArgumentException("Unterminated array in JSON")
    }

    private fun parseString(): JsonString {
        expect('"')
        val sb = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            if (ch == '"') return JsonString(sb.toString())
            if (ch == '\\') {
                if (pos >= src.length) throw IllegalArgumentException("Unexpected end of string escape at position $pos")
                when (val esc = src[pos++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (pos + 4 > src.length) throw IllegalArgumentException("Incomplete unicode escape at position $pos")
                        val hex = src.substring(pos, pos + 4)
                        pos += 4
                        val codePoint = hex.toIntOrNull(16) ?: throw IllegalArgumentException("Invalid unicode escape '\\u$hex' at position $pos")
                        sb.append(codePoint.toChar())
                    }
                    else -> throw IllegalArgumentException("Invalid escape sequence '\\$esc' at position $pos")
                }
            } else {
                sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated string in JSON")
    }

    private fun parseNumber(): JsonNumber {
        val start = pos
        if (pos < src.length && src[pos] == '-') pos++
        while (pos < src.length && src[pos] in '0'..'9') pos++
        if (pos < src.length && src[pos] == '.') {
            pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
        }
        if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
            pos++
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
        }
        val text = src.substring(start, pos)
        return JsonNumber(text)
    }

    private fun parseBoolean(): JsonBoolean {
        if (src.startsWith("true", pos)) {
            pos += 4
            return JsonBoolean(true)
        }
        if (src.startsWith("false", pos)) {
            pos += 4
            return JsonBoolean(false)
        }
        throw IllegalArgumentException("Expected boolean at position $pos")
    }

    private fun parseNull(): JsonNull {
        if (src.startsWith("null", pos)) {
            pos += 4
            return JsonNull
        }
        throw IllegalArgumentException("Expected null at position $pos")
    }

    private fun skipWhitespace() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private fun expect(ch: Char) {
        if (pos >= src.length || src[pos] != ch) {
            throw IllegalArgumentException("Expected '$ch' at position $pos, but found '${src.getOrNull(pos) ?: "EOF"}'")
        }
        pos++
    }
}
