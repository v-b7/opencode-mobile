package ai.opencode.feature.transcript.markdown

/**
 * TeX written for KaTeX and GitHub, adjusted to what jlatexmath typesets.
 *
 * jlatexmath has `\textcolor{colour}{body}` but no `\color`: both KaTeX's `\color{c}{body}` and
 * TeX's declaration `\color{c} body` (which colours to the end of its group) become `\textcolor`.
 * In `\text{…}`, jlatexmath drops the space after a nested text-style command
 * (`\text{\textbf{Critical} — …}`); `\ ` keeps it.
 */
object MathSource {
    private val textStyles = setOf("textbf", "textit", "texttt", "textsf", "textrm")

    fun normalize(source: String): String {
        if (!source.contains('\\')) return source
        return rewrite(source, 0, source.length, inText = false)
    }

    private fun rewrite(source: String, start: Int, end: Int, inText: Boolean): String {
        val out = StringBuilder(end - start)
        var index = start
        while (index < end) {
            val character = source[index]
            if (character == '\\' && index + 1 < end) {
                if (!source[index + 1].isLetter()) {
                    out.append(source, index, index + 2)
                    index += 2
                    continue
                }
                var nameEnd = index + 1
                while (nameEnd < end && source[nameEnd].isLetter()) nameEnd++
                val name = source.substring(index + 1, nameEnd)
                if (name == "color") {
                    val rewritten = rewriteColor(source, index, nameEnd, end, inText)
                    if (rewritten != null) {
                        out.append(rewritten.text)
                        index = rewritten.end
                        continue
                    }
                } else if (name == "text" || (inText && name in textStyles)) {
                    val groupStart = skipWhitespace(source, nameEnd, end)
                    val groupEnd = if (groupStart < end && source[groupStart] == '{') closingBrace(source, groupStart, end) else -1
                    if (groupEnd >= 0) {
                        out.append(source, index, groupStart + 1)
                        out.append(rewrite(source, groupStart + 1, groupEnd, inText = true))
                        out.append('}')
                        index = groupEnd + 1
                        if (name != "text" && inText) {
                            val afterSpace = skipWhitespace(source, index, end)
                            if (afterSpace > index) {
                                out.append("\\ ")
                                index = afterSpace
                            }
                        }
                        continue
                    }
                }
                out.append(source, index, nameEnd)
                index = nameEnd
                continue
            }
            if (character == '{') {
                val close = closingBrace(source, index, end)
                if (close < 0) {
                    out.append(source, index, end)
                    break
                }
                out.append('{')
                out.append(rewrite(source, index + 1, close, inText))
                out.append('}')
                index = close + 1
                continue
            }
            out.append(character)
            index += 1
        }
        return out.toString()
    }

    private class Rewritten(val text: String, val end: Int)

    private fun rewriteColor(source: String, start: Int, nameEnd: Int, end: Int, inText: Boolean): Rewritten? {
        val colorStart = skipWhitespace(source, nameEnd, end)
        if (colorStart >= end || source[colorStart] != '{') return null
        val colorEnd = closingBrace(source, colorStart, end)
        if (colorEnd < 0) return null
        val color = source.substring(colorStart + 1, colorEnd).trim()
        val afterColor = colorEnd + 1
        val bodyStart = skipWhitespace(source, afterColor, end)
        val out = StringBuilder()
        out.append("\\textcolor{").append(color).append("}{")
        if (bodyStart < end && source[bodyStart] == '{') {
            val bodyEnd = closingBrace(source, bodyStart, end)
            if (bodyEnd < 0) return null
            out.append(rewrite(source, bodyStart + 1, bodyEnd, inText))
            out.append('}')
            return Rewritten(out.toString(), bodyEnd + 1)
        }
        out.append(rewrite(source, afterColor, end, inText))
        out.append('}')
        return Rewritten(out.toString(), end)
    }

    private fun skipWhitespace(source: String, start: Int, end: Int): Int {
        var index = start
        while (index < end && source[index].isWhitespace()) index++
        return index
    }

    /** The `}` matching the `{` at [open], or -1 when the group does not close before [end]. */
    private fun closingBrace(source: String, open: Int, end: Int): Int {
        var depth = 0
        var index = open
        while (index < end) {
            when (source[index]) {
                '\\' -> {
                    index += 2
                    continue
                }
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
            index++
        }
        return -1
    }
}
