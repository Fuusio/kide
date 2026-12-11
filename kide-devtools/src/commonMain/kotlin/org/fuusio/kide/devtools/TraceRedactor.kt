/* Kide
 *
 * Copyright 2025 - 2026 Marko Salmela.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.fuusio.kide.devtools

/**
 * Scrubs sensitive data from rendered trace payloads and state snapshots **before** they are
 * stored in a [TraceBuffer] or returned by [DebugHandle.currentState].
 *
 * Excluding an entire processor via `ExcludeFromHooks` or `KideDebug.install(filter = ...)`
 * prevents that processor from being traced at all, but shared state can still carry sensitive
 * fields (tokens, passwords, PII) into other traced processors. A [TraceRedactor] operates at
 * the field/content level so retained traces, MCP responses (`kide_get_trace`,
 * `kide_get_state`, `kide_list_processors`), and exported regression-test scaffolds
 * ([TraceTestGenerator]) never contain raw sensitive values.
 *
 * Compose multiple redactors with [plus]:
 *
 * ```kotlin
 * val redactor = TraceRedactor.fields("password", "accessToken", "pin") +
 *     TraceRedactor { text -> text.replace(jwtRegex, "[JWT]") }
 *
 * val buffer = TraceBuffer(redactor = redactor)
 * KideDebug.install(sharedBuffer = buffer)
 * UseCaseDebug.install(buffer = buffer)
 * ```
 *
 * Implementations must be thread-safe and pure. If a redactor throws, [TraceBuffer] catches
 * the failure, logs a warning, and substitutes `"[REDACTION_FAILED]"` rather than recording
 * unredacted text or disrupting the application.
 */
public fun interface TraceRedactor {

    /**
     * Returns a scrubbed copy of [text] with sensitive information removed or replaced.
     */
    public fun redact(text: String): String

    /**
     * Composes `this` redactor with [other], applying `this` first and then [other].
     */
    public operator fun plus(other: TraceRedactor): TraceRedactor = when {
        this === None -> other
        other === None -> this
        else -> TraceRedactor { text -> other.redact(this.redact(text)) }
    }

    public companion object {

        /** Default placeholder inserted in place of redacted field values. */
        public const val DEFAULT_REPLACEMENT: String = "[REDACTED]"

        /** No-op redactor that returns text unchanged. */
        public val None: TraceRedactor = TraceRedactor { it }

        /**
         * Creates a redactor that scrubs `fieldName=<value>` entries in Kotlin `data class`
         * `toString()` renderings (and similar `key=value` formats).
         *
         * Matching is boundary-aware so a field named `"pin"` will not match `"spinning=true"`.
         * Value scanning tracks balanced `(...)`, `[...]`, and `{...}` delimiters so nested
         * objects, lists, or maps assigned to a sensitive field are redacted as a whole without
         * corrupting surrounding fields.
         *
         * @param fieldNames Names of fields whose values should be redacted. Blank names are
         * ignored; if none remain, [None] is returned.
         * @param replacement Text substituted for each redacted value.
         * @param ignoreCase Whether field-name matching is case-insensitive (default `true`).
         */
        public fun fields(
            vararg fieldNames: String,
            replacement: String = DEFAULT_REPLACEMENT,
            ignoreCase: Boolean = true,
        ): TraceRedactor {
            val normalized = fieldNames
                .filter { it.isNotBlank() }
                .map { if (ignoreCase) it.lowercase() else it }
                .toSet()
            if (normalized.isEmpty()) return None
            return TraceRedactor { text ->
                redactFields(text, normalized, replacement, ignoreCase)
            }
        }
    }
}

private fun redactFields(
    text: String,
    fieldNames: Set<String>,
    replacement: String,
    ignoreCase: Boolean,
): String {
    val length = text.length
    if (length == 0) return text

    var out: StringBuilder? = null
    var cursor = 0
    var i = 0

    while (i < length) {
        if (isFieldBoundary(text, i)) {
            val nameStart = i
            var j = i
            while (j < length && isIdentifierChar(text[j])) {
                j++
            }
            if (j > nameStart && j < length && text[j] == '=') {
                val rawName = text.substring(nameStart, j)
                val lookup = if (ignoreCase) rawName.lowercase() else rawName
                if (lookup in fieldNames) {
                    val valueStart = j + 1
                    val valueEnd = findValueEnd(text, valueStart)
                    val builder = out ?: StringBuilder(length).also { out = it }
                    builder.append(text, cursor, valueStart)
                    builder.append(replacement)
                    cursor = valueEnd
                    i = valueEnd
                    continue
                }
            }
            i = if (j > i) j else i + 1
        } else {
            i++
        }
    }

    val builder = out ?: return text
    if (cursor < length) {
        builder.append(text, cursor, length)
    }
    return builder.toString()
}

private fun isFieldBoundary(text: String, index: Int): Boolean {
    if (index == 0) return true
    val prev = text[index - 1]
    return prev == '(' || prev == '{' || prev == '[' || prev == ',' || prev.isWhitespace()
}

private fun isIdentifierChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '_'

/**
 * Scans forward from [start] to the end of a `toString()` field value, respecting balanced
 * parentheses, brackets, and braces so nested data classes or collections are redacted intact.
 */
private fun findValueEnd(text: String, start: Int): Int {
    val length = text.length
    var i = start
    var parenDepth = 0
    var bracketDepth = 0
    var braceDepth = 0

    while (i < length) {
        when (text[i]) {
            '(' -> parenDepth++
            '[' -> bracketDepth++
            '{' -> braceDepth++
            ')' -> {
                if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) return i
                if (parenDepth > 0) parenDepth--
            }
            ']' -> {
                if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) return i
                if (bracketDepth > 0) bracketDepth--
            }
            '}' -> {
                if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) return i
                if (braceDepth > 0) braceDepth--
            }
            ',' -> {
                if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) return i
            }
        }
        i++
    }
    return length
}
