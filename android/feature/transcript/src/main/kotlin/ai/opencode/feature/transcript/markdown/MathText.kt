package ai.opencode.feature.transcript.markdown

/**
 * A formula that is only styled text, such as a KaTeX-coloured marker sentence
 * (`\color{#hex}{\text{\textbf{Good} — …}}`). Drawn as prose it wraps with the paragraph, instead
 * of an unbreakable typeset image.
 */
data class MathTextRun(
    val text: String,
    /** Packed opaque ARGB colour from the formula, or null to inherit the surrounding text colour. */
    val color: Int? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
)

/**
 * Parses formulas that only style text (`\color`, `\textcolor`, `\text`, `\textbf`, `\textit`,
 * `\texttt`, escapes and groups) into visible runs. Returns null for anything with mathematical
 * notation, including uncoloured text formulas, so the caller keeps the typeset image.
 */
object MathText {
    fun parse(source: String): List<MathTextRun>? {
        if (!source.contains('\\')) return null
        val parser = Parser(source)
        val runs = try {
            parser.parse()
        } catch (_: Unsupported) {
            return null
        }
        if (runs.isEmpty() || runs.none { it.text.isNotBlank() }) return null
        if (runs.none { it.color != null }) return null
        return runs
    }

    private class Unsupported : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private class Parser(private val source: String) {
        private var index = 0
        private val runs = ArrayList<MathTextRun>()

        fun parse(): List<MathTextRun> {
            parseMath(color = null, bold = false, italic = false, code = false, stopAtBrace = false)
            return runs
        }

        private fun parseMath(color: Int?, bold: Boolean, italic: Boolean, code: Boolean, stopAtBrace: Boolean) {
            var activeColor = color
            while (index < source.length) {
                val character = source[index]
                when {
                    character == '}' -> {
                        if (!stopAtBrace) fail()
                        index++
                        return
                    }
                    character.isWhitespace() -> {
                        index++
                    }
                    character == '{' -> {
                        index++
                        parseMath(activeColor, bold, italic, code, stopAtBrace = true)
                    }
                    character == '\\' -> {
                        val name = readCommand()
                        when (name) {
                            "color" -> {
                                val colorValue = readColor()
                                skipWhitespace()
                                if (index < source.length && source[index] == '{') {
                                    index++
                                    parseMath(colorValue, bold, italic, code, stopAtBrace = true)
                                } else {
                                    activeColor = colorValue
                                }
                            }
                            "textcolor", "fgcolor" -> {
                                val colorValue = readColor()
                                skipWhitespace()
                                expect('{')
                                parseMath(colorValue, bold, italic, code, stopAtBrace = true)
                            }
                            "text", "textrm", "textsf" -> parseTextGroup(activeColor, bold, italic, code)
                            "textbf" -> parseTextGroup(activeColor, bold = true, italic, code)
                            "textit" -> parseTextGroup(activeColor, bold, italic = true, code)
                            "texttt" -> parseTextGroup(activeColor, bold, italic, code = true)
                            "emph" -> parseTextGroup(activeColor, bold, italic = true, code)
                            "textnormal" -> parseTextGroup(activeColor, bold = false, italic = false, code = false)
                            else -> fail()
                        }
                    }
                    else -> fail()
                }
            }
            if (stopAtBrace) fail()
        }

        private fun parseText(color: Int?, bold: Boolean, italic: Boolean, code: Boolean, stopAtBrace: Boolean) {
            while (index < source.length) {
                val character = source[index]
                when {
                    character == '}' -> {
                        if (!stopAtBrace) fail()
                        index++
                        return
                    }
                    character.isWhitespace() -> {
                        skipWhitespace()
                        emit(" ", color, bold, italic, code)
                    }
                    character == '{' -> {
                        index++
                        parseText(color, bold, italic, code, stopAtBrace = true)
                    }
                    character == '\\' -> {
                        if (index + 1 >= source.length) fail()
                        val next = source[index + 1]
                        if (!next.isLetter()) {
                            when (next) {
                                '%', '$', '#', '_', '&', '{', '}' -> {
                                    index += 2
                                    emit(next.toString(), color, bold, italic, code)
                                }
                                ' ' -> {
                                    index += 2
                                    skipWhitespace()
                                    emit(" ", color, bold, italic, code)
                                }
                                else -> fail()
                            }
                            continue
                        }
                        val name = readCommand()
                        when (name) {
                            "color", "textcolor", "fgcolor" -> {
                                val colorValue = readColor()
                                skipWhitespace()
                                expect('{')
                                parseText(colorValue, bold, italic, code, stopAtBrace = true)
                            }
                            "text", "textrm", "textsf" -> parseTextGroup(color, bold, italic, code)
                            "textbf" -> parseTextGroup(color, bold = true, italic, code)
                            "textit", "emph" -> parseTextGroup(color, bold, italic = true, code)
                            "texttt" -> parseTextGroup(color, bold, italic, code = true)
                            "textnormal" -> parseTextGroup(color, bold = false, italic = false, code = false)
                            else -> fail()
                        }
                    }
                    else -> {
                        val start = index
                        while (index < source.length) {
                            val current = source[index]
                            if (current.isWhitespace() || current == '\\' || current == '{' || current == '}') break
                            index++
                        }
                        emit(
                            source.substring(start, index).replace('~', '\u00A0'),
                            color,
                            bold,
                            italic,
                            code,
                        )
                    }
                }
            }
            if (stopAtBrace) fail()
        }

        private fun parseTextGroup(color: Int?, bold: Boolean, italic: Boolean, code: Boolean) {
            skipWhitespace()
            expect('{')
            parseText(color, bold, italic, code, stopAtBrace = true)
        }

        private fun readCommand(): String {
            if (index >= source.length || source[index] != '\\') fail()
            index++
            val start = index
            while (index < source.length && source[index].isLetter()) index++
            if (start == index) fail()
            return source.substring(start, index)
        }

        private fun readColor(): Int {
            skipWhitespace()
            expect('{')
            val start = index
            var depth = 1
            while (index < source.length) {
                when (source[index]) {
                    '\\' -> index += 2
                    '{' -> {
                        depth++
                        index++
                    }
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            val raw = source.substring(start, index)
                            index++
                            return colorValue(raw)
                        }
                        index++
                    }
                    else -> index++
                }
            }
            fail()
        }

        private fun colorValue(raw: String): Int {
            val value = raw.trim()
            if (value.startsWith("#")) {
                val hex = value.substring(1)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail()
                val argb = when (hex.length) {
                    3 -> "FF" + hex.map { "$it$it" }.joinToString("")
                    6 -> "FF$hex"
                    else -> fail()
                }
                return argb.toLong(16).toInt()
            }
            return namedColors[value.lowercase()] ?: fail()
        }

        private fun skipWhitespace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        private fun expect(character: Char) {
            if (index >= source.length || source[index] != character) fail()
            index++
        }

        private fun emit(text: String, color: Int?, bold: Boolean, italic: Boolean, code: Boolean) {
            if (text.isEmpty()) return
            val last = runs.lastOrNull()
            if (last != null && last.color == color && last.bold == bold && last.italic == italic && last.code == code) {
                runs[runs.lastIndex] = last.copy(text = last.text + text)
            } else {
                runs += MathTextRun(text, color, bold, italic, code)
            }
        }

        private fun fail(): Nothing = throw Unsupported()
    }

    private val namedColors: Map<String, Int> = mapOf(
        "black" to 0xFF000000.toInt(),
        "white" to 0xFFFFFFFF.toInt(),
        "red" to 0xFFFF0000.toInt(),
        "green" to 0xFF008000.toInt(),
        "lime" to 0xFF00FF00.toInt(),
        "blue" to 0xFF0000FF.toInt(),
        "yellow" to 0xFFFFFF00.toInt(),
        "cyan" to 0xFF00FFFF.toInt(),
        "aqua" to 0xFF00FFFF.toInt(),
        "magenta" to 0xFFFF00FF.toInt(),
        "fuchsia" to 0xFFFF00FF.toInt(),
        "gray" to 0xFF808080.toInt(),
        "grey" to 0xFF808080.toInt(),
        "darkgray" to 0xFFA9A9A9.toInt(),
        "darkgrey" to 0xFFA9A9A9.toInt(),
        "lightgray" to 0xFFD3D3D3.toInt(),
        "lightgrey" to 0xFFD3D3D3.toInt(),
        "silver" to 0xFFC0C0C0.toInt(),
        "maroon" to 0xFF800000.toInt(),
        "olive" to 0xFF808000.toInt(),
        "purple" to 0xFF800080.toInt(),
        "teal" to 0xFF008080.toInt(),
        "navy" to 0xFF000080.toInt(),
        "orange" to 0xFFFFA500.toInt(),
        "pink" to 0xFFFFC0CB.toInt(),
        "brown" to 0xFFA52A2A.toInt(),
        "violet" to 0xFFEE82EE.toInt(),
    )
}
