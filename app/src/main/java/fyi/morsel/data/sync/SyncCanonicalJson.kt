package fyi.morsel.data.sync

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Integer-only RFC 8785 canonical JSON encoder and validator for Morsel Sync v1 (specs/device-sync.md Section 4.5).
 *
 * - Object keys are sorted by UTF-16 code units (standard Kotlin [String.compareTo]).
 * - Strings are escaped per RFC 8785 Section 3.2.2.2 (`\"`, `\\`, `\b`, `\t`, `\n`, `\f`, `\r`, `\u00xx` lowercase
 *   for remaining U+0000..U+001F; all other Unicode scalar values emitted verbatim as UTF-8; unpaired surrogates
 *   rejected).
 * - Numbers MUST be base-10 integers fitting in [Long]; floating-point numbers, exponents, and `-0` are rejected.
 */
object CanonicalJson {
    private val INTEGER_REGEX = Regex("^(0|-?[1-9][0-9]*)$")
    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )
    private val jsonParser = Json {
        isLenient = false
        allowTrailingComma = false
    }

    fun encodeToString(element: JsonElement): String {
        val sb = StringBuilder()
        writeElement(element, sb)
        return sb.toString()
    }

    fun encodeToBytes(element: JsonElement): ByteArray = encodeToString(element).toByteArray(Charsets.UTF_8)

    fun parse(json: String): JsonElement {
        val element = jsonParser.parseToJsonElement(json)
        validateElement(element)
        return element
    }

    fun parse(bytes: ByteArray): JsonElement = parse(bytes.toString(Charsets.UTF_8))

    fun parseObject(json: String): JsonObject = parse(json) as? JsonObject
        ?: throw IllegalArgumentException("Expected a JSON object")

    /**
     * Builds a group `value` object from [knownFields] (omitting `null` entries) while preserving any unknown keys
     * from [existing] verbatim for forward compatibility (Section 5.6).
     */
    fun mergePreservingUnknownFields(
        existing: JsonObject?,
        knownFields: Map<String, JsonElement?>,
        knownKeys: Set<String>
    ): JsonObject {
        val merged = LinkedHashMap<String, JsonElement>()
        if (existing != null) {
            for ((key, value) in existing) {
                if (key !in knownKeys) {
                    validateElement(value)
                    merged[key] = value
                }
            }
        }
        for ((key, value) in knownFields) {
            if (value != null && value !is JsonNull) {
                validateElement(value)
                merged[key] = value
            }
        }
        return JsonObject(merged)
    }

    fun validateElement(element: JsonElement) {
        when (element) {
            is JsonNull -> Unit

            is JsonPrimitive -> {
                if (element.isString) {
                    validateNoUnpairedSurrogates(element.content)
                } else {
                    validateNonStringPrimitive(element)
                }
            }

            is JsonArray -> {
                for (item in element) {
                    validateElement(item)
                }
            }

            is JsonObject -> {
                for ((key, value) in element) {
                    validateNoUnpairedSurrogates(key)
                    validateElement(value)
                }
            }
        }
    }

    private fun writeElement(element: JsonElement, out: StringBuilder) {
        when (element) {
            is JsonNull -> out.append("null")

            is JsonPrimitive -> {
                if (element.isString) {
                    writeEscapedString(element.content, out)
                } else {
                    out.append(validateNonStringPrimitive(element))
                }
            }

            is JsonArray -> {
                out.append('[')
                for (index in element.indices) {
                    if (index > 0) out.append(',')
                    writeElement(element[index], out)
                }
                out.append(']')
            }

            is JsonObject -> {
                out.append('{')
                val sortedKeys = element.keys.sorted()
                for (index in sortedKeys.indices) {
                    if (index > 0) out.append(',')
                    val key = sortedKeys[index]
                    writeEscapedString(key, out)
                    out.append(':')
                    writeElement(element.getValue(key), out)
                }
                out.append('}')
            }
        }
    }

    private fun validateNonStringPrimitive(primitive: JsonPrimitive): String {
        val raw = primitive.content
        if (raw == "true" || raw == "false") return raw
        require(INTEGER_REGEX.matches(raw)) {
            "Canonical sync JSON only permits integers (got '$raw')"
        }
        val parsed = raw.toLongOrNull()
            ?: throw IllegalArgumentException("Canonical sync JSON integer out of 64-bit signed range: '$raw'")
        return parsed.toString()
    }

    private fun writeEscapedString(value: String, out: StringBuilder) {
        validateNoUnpairedSurrogates(value)
        out.append('"')
        for (i in value.indices) {
            val ch = value[i]
            when (ch) {
                '"' -> out.append("\\\"")

                '\\' -> out.append("\\\\")

                '\b' -> out.append("\\b")

                '\t' -> out.append("\\t")

                '\n' -> out.append("\\n")

                '\u000C' -> out.append("\\f")

                '\r' -> out.append("\\r")

                else -> {
                    val code = ch.code
                    if (code < 0x20) {
                        out.append("\\u00")
                        out.append(HEX_DIGITS[(code ushr 4) and 0x0F])
                        out.append(HEX_DIGITS[code and 0x0F])
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        out.append('"')
    }

    private fun validateNoUnpairedSurrogates(value: String) {
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (Character.isHighSurrogate(ch)) {
                require(i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                    "Unpaired high surrogate at index $i"
                }
                i += 2
            } else {
                require(!Character.isLowSurrogate(ch)) {
                    "Unpaired low surrogate at index $i"
                }
                i += 1
            }
        }
    }
}

/**
 * Exact integer E7 coordinate conversion (degrees * 10^7, rounded half away from zero) per Section 5.2.
 */
object SyncCoordinates {
    private const val SCALE_POWER = 7
    private const val SCALE_DIVISOR = 10_000_000.0

    fun toE7(degrees: Double): Long {
        require(degrees.isFinite()) { "Coordinate must be finite (got $degrees)" }
        return BigDecimal.valueOf(degrees)
            .movePointRight(SCALE_POWER)
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()
    }

    fun fromE7(e7: Long): Double = e7.toDouble() / SCALE_DIVISOR
}
