package br.com.xlinx.habblaud

/** Texto SVG já posicionado no sistema de coordenadas do usuário (antes do viewBox). */
internal data class SvgTextRun(
    val text: String,
    val x: Double,
    val y: Double,
    val size: Double,
    val anchor: String,
    val baseline: String,
    val fill: String?,
    val bold: Boolean,
    /** Matriz afim a, b, c, d, e, f acumulada dos ancestrais e do próprio elemento. */
    val matrix: DoubleArray,
)

private val tagPattern = Regex("""<!--[\s\S]*?-->|<\?[\s\S]*?\?>|<!\[CDATA\[([\s\S]*?)]]>|<(/?)([A-Za-z_][\w:.-]*)((?:\s+[^>]*?)?)(/?)>""")
private val attributePattern = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
private val transformPattern = Regex("""(matrix|translate|scale|rotate|skewX|skewY)\s*\(([^)]*)\)""")
private val numberPattern = Regex("""^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?""")
private val hiddenContainers = setOf("defs", "symbol", "marker", "clipPath", "mask", "pattern", "style", "script", "title", "desc", "foreignObject")
private val identity = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

private fun multiply(m: DoubleArray, n: DoubleArray) = doubleArrayOf(
    m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1],
    m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3],
    m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5],
)

internal fun parseSvgTransform(value: String?): DoubleArray {
    var result = identity
    if (value == null) return result
    for (match in transformPattern.findAll(value)) {
        val a = match.groupValues[2].split(Regex("[\\s,]+")).mapNotNull { it.toDoubleOrNull() }
        val m = when (match.groupValues[1]) {
            "matrix" -> if (a.size == 6) a.toDoubleArray() else identity
            "translate" -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, a.getOrElse(0) { 0.0 }, a.getOrElse(1) { 0.0 })
            "scale" -> a.getOrElse(0) { 1.0 }.let { sx -> doubleArrayOf(sx, 0.0, 0.0, a.getOrElse(1) { sx }, 0.0, 0.0) }
            "rotate" -> {
                val r = a.getOrElse(0) { 0.0 } * kotlin.math.PI / 180
                val c = kotlin.math.cos(r); val s = kotlin.math.sin(r)
                val cx = a.getOrElse(1) { 0.0 }; val cy = a.getOrElse(2) { 0.0 }
                multiply(multiply(doubleArrayOf(1.0, 0.0, 0.0, 1.0, cx, cy), doubleArrayOf(c, s, -s, c, 0.0, 0.0)), doubleArrayOf(1.0, 0.0, 0.0, 1.0, -cx, -cy))
            }
            "skewX" -> doubleArrayOf(1.0, 0.0, kotlin.math.tan(a.getOrElse(0) { 0.0 } * kotlin.math.PI / 180), 1.0, 0.0, 0.0)
            else -> doubleArrayOf(1.0, kotlin.math.tan(a.getOrElse(0) { 0.0 } * kotlin.math.PI / 180), 0.0, 1.0, 0.0, 0.0)
        }
        result = multiply(result, m)
    }
    return result
}

private fun decodeEntities(text: String): String = Regex("&(#x[0-9a-fA-F]+|#\\d+|lt|gt|amp|quot|apos|nbsp);").replace(text) {
    val v = it.groupValues[1]
    when {
        v.startsWith("#x") -> v.drop(2).toIntOrNull(16)?.let(::codePoint) ?: ""
        v.startsWith("#") -> v.drop(1).toIntOrNull()?.let(::codePoint) ?: ""
        v == "lt" -> "<"; v == "gt" -> ">"; v == "amp" -> "&"; v == "quot" -> "\""; v == "apos" -> "'"
        else -> " "
    }
}

private fun codePoint(value: Int): String = when {
    value in 0..0xFFFF -> value.toChar().toString()
    value in 0x10000..0x10FFFF -> (value - 0x10000).let { charArrayOf((0xD800 + (it shr 10)).toChar(), (0xDC00 + (it and 0x3FF)).toChar()).concatToString() }
    else -> ""
}

private fun length(value: String?, fontSize: Double): Double? {
    val v = value?.trim()?.split(Regex("[\\s,]+"))?.firstOrNull() ?: return null
    val n = numberPattern.find(v)?.value?.toDoubleOrNull() ?: return null
    return if (v.endsWith("em")) n * fontSize else n
}

/** Lê atributos de apresentação, inclusive os declarados em style="...". */
private class Style(val attributes: Map<String, String>) {
    private val inline = attributes["style"].orEmpty().split(';').mapNotNull { part ->
        part.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() }
    }.toMap()
    operator fun get(name: String): String? = inline[name] ?: attributes[name]
}

private class TextState(
    val matrix: DoubleArray, var size: Double, var anchor: String, var baseline: String, var fill: String?, var bold: Boolean,
    var x: Double, var y: Double, var hasPosition: Boolean = true,
)

/** Extrai os textos visíveis de um SVG; o desenho de formas continua com o SVGDOM do Skia. */
internal fun parseSvgText(source: String): List<SvgTextRun> {
    val runs = mutableListOf<SvgTextRun>()
    val matrices = ArrayDeque<DoubleArray>().apply { addLast(identity) }
    val names = ArrayDeque<String>()
    val texts = ArrayDeque<TextState>()
    var hidden = 0
    var pending: TextState? = null
    fun append(raw: String) {
        val state = texts.lastOrNull() ?: return
        if (hidden > 0) return
        val text = decodeEntities(raw).replace(Regex("\\s+"), " ")
        if (text.isBlank()) return
        val previous = runs.lastOrNull()
        if (!state.hasPosition && previous != null && pending == null) {
            runs[runs.lastIndex] = previous.copy(text = previous.text + text)
        } else {
            runs += SvgTextRun(text.trim(), state.x, state.y, state.size, state.anchor, state.baseline, state.fill, state.bold, state.matrix)
        }
        state.hasPosition = false
        pending = null
    }
    var index = 0
    for (match in tagPattern.findAll(source)) {
        append(source.substring(index, match.range.first))
        index = match.range.last + 1
        if (match.value.startsWith("<![CDATA[")) { append(match.groupValues[1]); continue }
        if (match.value.startsWith("<!--") || match.value.startsWith("<?")) continue
        val name = match.groupValues[3].substringAfter(':')
        if (match.groupValues[2] == "/") {
            if (names.isEmpty()) continue
            val closed = names.removeLast()
            matrices.removeLast()
            if (closed in hiddenContainers) hidden--
            if (closed == "text" || closed == "tspan") texts.removeLastOrNull()
            continue
        }
        val attributes = attributePattern.findAll(match.groupValues[4]).associate { it.groupValues[1] to (it.groups[2]?.value ?: it.groupValues[3]) }
        val style = Style(attributes)
        val matrix = multiply(matrices.last(), parseSvgTransform(attributes["transform"]))
        if (name == "text" || name == "tspan") {
            val parent = texts.lastOrNull()
            val size = length(style["font-size"], parent?.size ?: 16.0) ?: parent?.size ?: 16.0
            val x = length(attributes["x"], size)
            val y = length(attributes["y"], size)
            val dy = length(attributes["dy"], size) ?: 0.0
            val dx = length(attributes["dx"], size) ?: 0.0
            val weight = style["font-weight"]
            val state = TextState(
                matrix = if (name == "text") matrix else parent?.matrix ?: matrix,
                size = size,
                anchor = style["text-anchor"] ?: parent?.anchor ?: "start",
                baseline = style["dominant-baseline"] ?: style["alignment-baseline"] ?: parent?.baseline ?: "auto",
                fill = style["fill"] ?: parent?.fill,
                bold = weight?.let { it == "bold" || it == "bolder" || (it.toIntOrNull() ?: 0) >= 600 } ?: parent?.bold ?: false,
                x = (x ?: parent?.x ?: 0.0) + dx,
                y = (y ?: parent?.y ?: 0.0) + dy,
                hasPosition = name == "text" || x != null || y != null || dy != 0.0 || dx != 0.0,
            )
            if (match.groupValues[5] != "/") {
                if (state.hasPosition) pending = state
                texts.addLast(state)
            }
        }
        if (match.groupValues[5] == "/") continue
        names.addLast(name)
        matrices.addLast(matrix)
        if (name in hiddenContainers) hidden++
    }
    return runs.filter { it.text.isNotBlank() }
}
