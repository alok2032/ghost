package com.ayra.ai.app.ai.studios

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin Android Canvas Vector-to-PNG Rasterizer.
 * Renders real AI-authored `<svg>` illustrations (gradients, nested `<g transform="...">` groups,
 * cubic/quadratic paths, polygons, polylines, circles, ellipses, rectangles, lines) directly onto
 * an offscreen hardware-independent [Bitmap] and saves verified PNG artwork without any external libraries.
 */
object AyraVectorRasterizer {

    private data class GradientDef(
        val isRadial: Boolean,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val cx: Float,
        val cy: Float,
        val r: Float,
        val colors: IntArray,
        val stops: FloatArray
    )

    private data class SvgNodeFrame(
        val tagName: String,
        val mergedAttrs: Map<String, String>,
        val savedCanvas: Boolean
    )

    fun extractSvgMarkup(rawText: String): String? {
        val stripped = rawText
            .replace(Regex("```(?:svg|xml|html)?\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = stripped.indexOf("<svg", ignoreCase = true)
        val end = stripped.lastIndexOf("</svg>", ignoreCase = true)
        if (start < 0 || end <= start) return null
        val svg = stripped.substring(start, end + 6)
        val shapeCount = Regex("<(rect|circle|ellipse|path|polygon|polyline|line)\\b", RegexOption.IGNORE_CASE)
            .findAll(svg)
            .count()
        return if (shapeCount >= 3) svg else null
    }

    fun rasterizeSvgToPng(
        context: Context,
        svgMarkup: String,
        width: Int = 800,
        height: Int = 800
    ): File? {
        val cleanSvg = extractSvgMarkup(svgMarkup) ?: return null
        val viewBoxMatch = Regex("viewBox\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(cleanSvg)
        var vbX = 0f
        var vbY = 0f
        var vbW = width.toFloat()
        var vbH = height.toFloat()
        if (viewBoxMatch != null) {
            val nums = viewBoxMatch.groupValues[1].trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
            if (nums.size == 4 && nums[2] > 0f && nums[3] > 0f) {
                vbX = nums[0]
                vbY = nums[1]
                vbW = nums[2]
                vbH = nums[3]
            }
        }

        val gradients = parseGradients(cleanSvg, vbW, vbH)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.parseColor("#0B1020"))
        canvas.save()
        canvas.scale(width.toFloat() / vbW, height.toFloat() / vbH)
        canvas.translate(-vbX, -vbY)

        val drawnElements = renderSvgWithXmlParser(cleanSvg, canvas, gradients, vbW, vbH)
        canvas.restore()

        if (drawnElements < 3) {
            bitmap.recycle()
            return null
        }

        val outDir = File(context.filesDir, "generated_images").apply { if (!exists()) mkdirs() }
        val outFile = File(outDir, "ayra_vec_${System.currentTimeMillis()}.png")
        return try {
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
            }
            bitmap.recycle()
            outFile
        } catch (e: Exception) {
            bitmap.recycle()
            outFile.delete()
            null
        }
    }

    private fun renderSvgWithXmlParser(
        cleanSvg: String,
        canvas: Canvas,
        gradients: Map<String, GradientDef>,
        vbW: Float,
        vbH: Float
    ): Int {
        var drawnElements = 0
        val stack = ArrayDeque<SvgNodeFrame>()
        var insideDefsDepth = 0

        val parsedCleanly = runCatching {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
            }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(cleanSvg))

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (tag == "defs" || insideDefsDepth > 0) {
                            insideDefsDepth++
                        } else {
                            val ownAttrs = linkedMapOf<String, String>()
                            for (i in 0 until parser.attributeCount) {
                                val attrName = parser.getAttributeName(i).lowercase(Locale.ROOT)
                                val attrVal = parser.getAttributeValue(i).orEmpty()
                                ownAttrs[attrName] = attrVal
                            }
                            val parentAttrs = stack.lastOrNull()?.mergedAttrs.orEmpty()
                            val mergedAttrs = mergeInheritableAttrs(parentAttrs, ownAttrs)
                            val transformAttr = ownAttrs["transform"]
                            val didPushMatrix = !transformAttr.isNullOrBlank()
                            if (didPushMatrix) {
                                canvas.save()
                                applySvgTransform(canvas, transformAttr!!)
                            }
                            stack.addLast(SvgNodeFrame(tagName = tag, mergedAttrs = mergedAttrs, savedCanvas = didPushMatrix))

                            if (tag == "text") {
                                val textBody = runCatching { parser.nextText() }.getOrDefault("").trim()
                                if (textBody.isNotBlank()) {
                                    drawTextElement(canvas, mergedAttrs, gradients, vbW, vbH, textBody)
                                }
                                // nextText() advances parser to matching END_TAG; pop frame immediately
                                val popped = stack.removeLastOrNull()
                                if (popped?.savedCanvas == true) canvas.restore()
                            } else {
                                if (drawSvgShape(tag, mergedAttrs, canvas, gradients)) {
                                    drawnElements++
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (insideDefsDepth > 0) {
                            insideDefsDepth--
                        } else {
                            val popped = stack.removeLastOrNull()
                            if (popped?.savedCanvas == true) {
                                canvas.restore()
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
        }

        while (stack.isNotEmpty()) {
            val popped = stack.removeLast()
            if (popped.savedCanvas) canvas.restore()
        }

        // Safe fallback to regex attribute extraction if LLM returned slightly malformed XML
        if (parsedCleanly.isFailure && drawnElements < 3) {
            val tagRegex = Regex("<(rect|circle|ellipse|line|polygon|polyline|path|text)\\b([^>]*?)(?:/>|>([\\s\\S]*?)</\\1>)", RegexOption.IGNORE_CASE)
            for (match in tagRegex.findAll(cleanSvg)) {
                val tag = match.groupValues[1].lowercase(Locale.ROOT)
                val attrs = parseAttributes(match.groupValues[2])
                val body = match.groupValues.getOrNull(3).orEmpty()
                val transformAttr = attrs["transform"]
                if (!transformAttr.isNullOrBlank()) {
                    canvas.save()
                    applySvgTransform(canvas, transformAttr)
                }
                if (tag == "text") {
                    val cleanText = body.replace(Regex("<[^>]+>"), "").trim()
                    if (cleanText.isNotBlank()) {
                        drawTextElement(canvas, attrs, gradients, vbW, vbH, cleanText)
                    }
                } else if (drawSvgShape(tag, attrs, canvas, gradients)) {
                    drawnElements++
                }
                if (!transformAttr.isNullOrBlank()) {
                    canvas.restore()
                }
            }
        }
        return drawnElements
    }

    private fun mergeInheritableAttrs(
        parent: Map<String, String>,
        own: Map<String, String>
    ): Map<String, String> {
        val merged = linkedMapOf<String, String>()
        val inheritableKeys = listOf(
            "fill", "fill-opacity", "stroke", "stroke-width", "stroke-opacity", "stroke-linecap"
        )
        for (k in inheritableKeys) {
            parent[k]?.let { merged[k] = it }
        }
        val parentStyle = parent["style"]
        val ownStyle = own["style"]
        if (!parentStyle.isNullOrBlank() && !ownStyle.isNullOrBlank()) {
            merged["style"] = "$parentStyle;$ownStyle"
        } else if (!parentStyle.isNullOrBlank()) {
            merged["style"] = parentStyle
        }
        own.forEach { (k, v) ->
            if (k != "transform" && k != "style") {
                merged[k] = v
            }
        }
        if (!ownStyle.isNullOrBlank() && merged["style"] == null) {
            merged["style"] = ownStyle
        }
        val parentOpacity = parseNum(parent["opacity"] ?: extractStyleProp(parentStyle, "opacity"), 1f).coerceIn(0f, 1f)
        val ownOpacity = parseNum(own["opacity"] ?: extractStyleProp(ownStyle, "opacity"), 1f).coerceIn(0f, 1f)
        val combinedOpacity = (parentOpacity * ownOpacity).coerceIn(0f, 1f)
        if (combinedOpacity < 1f) {
            merged["opacity"] = combinedOpacity.toString()
        }
        return merged
    }

    private fun applySvgTransform(canvas: Canvas, transformSpec: String) {
        val cmdRegex = Regex("(translate|scale|rotate|matrix)\\s*\\(([^)]*)\\)", RegexOption.IGNORE_CASE)
        for (match in cmdRegex.findAll(transformSpec)) {
            val op = match.groupValues[1].lowercase(Locale.ROOT)
            val nums = match.groupValues[2].trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
            when (op) {
                "translate" -> if (nums.isNotEmpty()) {
                    canvas.translate(nums[0], nums.getOrElse(1) { 0f })
                }
                "scale" -> if (nums.isNotEmpty()) {
                    val sx = nums[0]
                    val sy = nums.getOrElse(1) { sx }
                    canvas.scale(sx, sy)
                }
                "rotate" -> if (nums.isNotEmpty()) {
                    val deg = nums[0]
                    val px = nums.getOrElse(1) { 0f }
                    val py = nums.getOrElse(2) { 0f }
                    canvas.rotate(deg, px, py)
                }
                "matrix" -> if (nums.size >= 6) {
                    val m = Matrix()
                    m.setValues(
                        floatArrayOf(
                            nums[0], nums[2], nums[4],
                            nums[1], nums[3], nums[5],
                            0f, 0f, 1f
                        )
                    )
                    canvas.concat(m)
                }
            }
        }
    }

    private fun drawSvgShape(
        tag: String,
        attrs: Map<String, String>,
        canvas: Canvas,
        gradients: Map<String, GradientDef>
    ): Boolean {
        val fillPaint = buildPaint(attrs, gradients, isStroke = false)
        val strokePaint = buildPaint(attrs, gradients, isStroke = true)
        when (tag) {
            "rect" -> {
                val x = parseNum(attrs["x"], 0f)
                val y = parseNum(attrs["y"], 0f)
                val w = parseNum(attrs["width"], 0f)
                val h = parseNum(attrs["height"], 0f)
                val rx = parseNum(attrs["rx"] ?: attrs["ry"], 0f)
                if (w > 0f && h > 0f) {
                    val rect = RectF(x, y, x + w, y + h)
                    fillPaint?.let { canvas.drawRoundRect(rect, rx, rx, it) }
                    strokePaint?.let { canvas.drawRoundRect(rect, rx, rx, it) }
                    return true
                }
            }
            "circle" -> {
                val cx = parseNum(attrs["cx"], 0f)
                val cy = parseNum(attrs["cy"], 0f)
                val r = parseNum(attrs["r"], 0f)
                if (r > 0f) {
                    fillPaint?.let { canvas.drawCircle(cx, cy, r, it) }
                    strokePaint?.let { canvas.drawCircle(cx, cy, r, it) }
                    return true
                }
            }
            "ellipse" -> {
                val cx = parseNum(attrs["cx"], 0f)
                val cy = parseNum(attrs["cy"], 0f)
                val rx = parseNum(attrs["rx"], 0f)
                val ry = parseNum(attrs["ry"], 0f)
                if (rx > 0f && ry > 0f) {
                    val rect = RectF(cx - rx, cy - ry, cx + rx, cy + ry)
                    fillPaint?.let { canvas.drawOval(rect, it) }
                    strokePaint?.let { canvas.drawOval(rect, it) }
                    return true
                }
            }
            "line" -> {
                val x1 = parseNum(attrs["x1"], 0f)
                val y1 = parseNum(attrs["y1"], 0f)
                val x2 = parseNum(attrs["x2"], 0f)
                val y2 = parseNum(attrs["y2"], 0f)
                (strokePaint ?: fillPaint)?.let { p ->
                    p.style = Paint.Style.STROKE
                    if (p.strokeWidth <= 0f) p.strokeWidth = 3f
                    canvas.drawLine(x1, y1, x2, y2, p)
                    return true
                }
            }
            "polygon", "polyline" -> {
                val pts = (attrs["points"] ?: "").trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                if (pts.size >= 4) {
                    val p = Path()
                    p.moveTo(pts[0], pts[1])
                    var idx = 2
                    while (idx + 1 < pts.size) {
                        p.lineTo(pts[idx], pts[idx + 1])
                        idx += 2
                    }
                    if (tag == "polygon") p.close()
                    val explicitFill = attrs["fill"] ?: extractStyleProp(attrs["style"], "fill")
                    if (tag == "polygon" || (explicitFill != null && !explicitFill.equals("none", ignoreCase = true))) {
                        fillPaint?.let { canvas.drawPath(p, it) }
                    }
                    strokePaint?.let { canvas.drawPath(p, it) }
                    return true
                }
            }
            "path" -> {
                val d = attrs["d"].orEmpty()
                val path = parseSvgPath(d)
                if (!path.isEmpty) {
                    fillPaint?.let { canvas.drawPath(path, it) }
                    strokePaint?.let { canvas.drawPath(path, it) }
                    return true
                }
            }
        }
        return false
    }

    private fun drawTextElement(
        canvas: Canvas,
        attrs: Map<String, String>,
        gradients: Map<String, GradientDef>,
        vbW: Float,
        vbH: Float,
        cleanText: String
    ) {
        val fillPaint = buildPaint(attrs, gradients, isStroke = false)
        val x = parseNum(attrs["x"], vbW * 0.5f)
        val y = parseNum(attrs["y"], vbH * 0.9f)
        val fontSize = parseNum(attrs["font-size"], 26f)
        val p = (fillPaint ?: Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }).apply {
            textSize = fontSize
            if (attrs["text-anchor"].equals("middle", ignoreCase = true)) {
                textAlign = Paint.Align.CENTER
            }
        }
        canvas.drawText(cleanText, x, y, p)
    }

    private fun parseGradients(svg: String, vbW: Float, vbH: Float): Map<String, GradientDef> {
        val map = linkedMapOf<String, GradientDef>()
        val gradRegex = Regex("<(linearGradient|radialGradient)\\b([^>]*)>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE)
        val stopRegex = Regex("<stop\\b([^>]*)/?>", RegexOption.IGNORE_CASE)

        for (m in gradRegex.findAll(svg)) {
            val isRadial = m.groupValues[1].equals("radialGradient", ignoreCase = true)
            val attrs = parseAttributes(m.groupValues[2])
            val id = attrs["id"]?.trim().orEmpty()
            if (id.isBlank()) continue
            val stopsBody = m.groupValues[3]
            val colors = mutableListOf<Int>()
            val offsets = mutableListOf<Float>()
            for (sm in stopRegex.findAll(stopsBody)) {
                val sa = parseAttributes(sm.groupValues[1])
                val colStr = sa["stop-color"] ?: extractStyleProp(sa["style"], "stop-color") ?: "#FFFFFF"
                val op = parseNum(sa["stop-opacity"] ?: extractStyleProp(sa["style"], "stop-opacity"), 1f)
                val parsedColor = parseSvgColor(colStr, op) ?: Color.WHITE
                val off = parseCoordOrPercent(sa["offset"], 1f, if (offsets.isEmpty()) 0f else 1f)
                colors.add(parsedColor)
                offsets.add(off.coerceIn(0f, 1f))
            }
            if (colors.size < 2) {
                val base = colors.firstOrNull() ?: Color.CYAN
                colors.add(base)
                offsets.add(1f)
            }
            val sortedStops = offsets.zip(colors).sortedBy { it.first }
            map[id] = GradientDef(
                isRadial = isRadial,
                x1 = parseCoordOrPercent(attrs["x1"], vbW, 0f),
                y1 = parseCoordOrPercent(attrs["y1"], vbH, 0f),
                x2 = parseCoordOrPercent(attrs["x2"], vbW, 0f),
                y2 = parseCoordOrPercent(attrs["y2"], vbH, vbH),
                cx = parseCoordOrPercent(attrs["cx"], vbW, vbW * 0.5f),
                cy = parseCoordOrPercent(attrs["cy"], vbH, vbH * 0.5f),
                r = parseCoordOrPercent(attrs["r"], max(vbW, vbH), max(vbW, vbH) * 0.5f).coerceAtLeast(1f),
                colors = sortedStops.map { it.second }.toIntArray(),
                stops = sortedStops.map { it.first }.toFloatArray()
            )
        }
        return map
    }

    private fun buildPaint(
        attrs: Map<String, String>,
        gradients: Map<String, GradientDef>,
        isStroke: Boolean
    ): Paint? {
        val styleAttr = attrs["style"]
        val overallOpacity = parseNum(attrs["opacity"] ?: extractStyleProp(styleAttr, "opacity"), 1f).coerceIn(0f, 1f)
        if (isStroke) {
            val rawStroke = attrs["stroke"] ?: extractStyleProp(styleAttr, "stroke") ?: return null
            if (rawStroke.equals("none", ignoreCase = true)) return null
            val strokeOp = parseNum(attrs["stroke-opacity"] ?: extractStyleProp(styleAttr, "stroke-opacity"), 1f)
            val color = parseSvgColor(rawStroke, overallOpacity * strokeOp) ?: return null
            return Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.color = color
                strokeWidth = parseNum(attrs["stroke-width"] ?: extractStyleProp(styleAttr, "stroke-width"), 2f).coerceAtLeast(0.5f)
                strokeCap = when ((attrs["stroke-linecap"] ?: "").lowercase(Locale.ROOT)) {
                    "round" -> Paint.Cap.ROUND
                    "square" -> Paint.Cap.SQUARE
                    else -> Paint.Cap.BUTT
                }
                strokeJoin = Paint.Join.ROUND
            }
        } else {
            val rawFill = attrs["fill"] ?: extractStyleProp(styleAttr, "fill") ?: "#FFFFFF"
            if (rawFill.equals("none", ignoreCase = true)) return null
            val fillOp = parseNum(attrs["fill-opacity"] ?: extractStyleProp(styleAttr, "fill-opacity"), 1f)
            val alphaMult = (overallOpacity * fillOp).coerceIn(0f, 1f)
            val urlMatch = Regex("url\\(#([^)]+)\\)", RegexOption.IGNORE_CASE).find(rawFill)
            if (urlMatch != null) {
                val g = gradients[urlMatch.groupValues[1].trim()]
                if (g != null) {
                    val shader = if (g.isRadial) {
                        RadialGradient(g.cx, g.cy, g.r, g.colors, g.stops, Shader.TileMode.CLAMP)
                    } else {
                        LinearGradient(g.x1, g.y1, g.x2, g.y2, g.colors, g.stops, Shader.TileMode.CLAMP)
                    }
                    return Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        this.shader = shader
                        alpha = (alphaMult * 255).toInt()
                    }
                }
            }
            val color = parseSvgColor(rawFill, alphaMult) ?: return null
            return Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                this.color = color
            }
        }
    }

    private fun parseAttributes(raw: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        val attrRegex = Regex("([a-zA-Z_:][a-zA-Z0-9_.:-]*)\\s*=\\s*([\"'])([\\s\\S]*?)\\2")
        for (m in attrRegex.findAll(raw)) {
            map[m.groupValues[1].lowercase(Locale.ROOT)] = m.groupValues[3]
        }
        return map
    }

    private fun extractStyleProp(style: String?, prop: String): String? {
        if (style.isNullOrBlank()) return null
        val m = Regex("(?:^|;)\\s*${Regex.escape(prop)}\\s*:\\s*([^;]+)", RegexOption.IGNORE_CASE).find(style)
        return m?.groupValues?.get(1)?.trim()
    }

    private fun parseCoordOrPercent(raw: String?, maxDim: Float, defaultVal: Float): Float {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return defaultVal
        return if (trimmed.endsWith("%")) {
            val pct = trimmed.dropLast(1).toFloatOrNull() ?: return defaultVal
            (pct / 100f) * maxDim
        } else {
            trimmed.replace("px", "").toFloatOrNull() ?: defaultVal
        }
    }

    private fun parseNum(raw: String?, defaultVal: Float): Float {
        if (raw.isNullOrBlank()) return defaultVal
        return raw.trim().replace("px", "").toFloatOrNull() ?: defaultVal
    }

    private val EXTENDED_CSS_COLORS = mapOf(
        "aliceblue" to "#f0f8ff", "antiquewhite" to "#faebd7", "aqua" to "#00ffff", "aquamarine" to "#7fffd4",
        "azure" to "#f0ffff", "beige" to "#f5f5dc", "bisque" to "#ffe4c4", "blanchedalmond" to "#ffebcd",
        "blueviolet" to "#8a2be2", "brown" to "#a52a2a", "burlywood" to "#deb887", "cadetblue" to "#5f9ea0",
        "chartreuse" to "#7fff00", "chocolate" to "#d2691e", "coral" to "#ff7f50", "cornflowerblue" to "#6495ed",
        "cornsilk" to "#fff8dc", "crimson" to "#dc143c", "darkblue" to "#00008b", "darkcyan" to "#008b8b",
        "darkgoldenrod" to "#b8860b", "darkgreen" to "#006400", "darkkhaki" to "#bdb76b", "darkmagenta" to "#8b008b",
        "darkolivegreen" to "#556b2f", "darkorange" to "#ff8c00", "darkorchid" to "#9932cc", "darkred" to "#8b0000",
        "darksalmon" to "#e9967a", "darkseagreen" to "#8fbc8f", "darkslateblue" to "#483d8b", "darkslategray" to "#2f4f4f",
        "darkturquoise" to "#00ced1", "darkviolet" to "#9400d3", "deeppink" to "#ff1493", "deepskyblue" to "#00bfff",
        "dimgray" to "#696969", "dimgrey" to "#696969", "dodgerblue" to "#1e90ff", "firebrick" to "#b22222",
        "floralwhite" to "#fffaf0", "forestgreen" to "#228b22", "fuchsia" to "#ff00ff", "gainsboro" to "#dcdcdc",
        "ghostwhite" to "#f8f8ff", "gold" to "#ffd700", "goldenrod" to "#daa520", "greenyellow" to "#adff2f",
        "honeydew" to "#f0fff0", "hotpink" to "#ff69b4", "indianred" to "#cd5c5c", "indigo" to "#4b0082",
        "ivory" to "#fffff0", "khaki" to "#f0e68c", "lavender" to "#e6e6fa", "lavenderblush" to "#fff0f5",
        "lawngreen" to "#7cfc00", "lemonchiffon" to "#fffacd", "lightblue" to "#add8e6", "lightcoral" to "#f08080",
        "lightcyan" to "#e0ffff", "lightgoldenrodyellow" to "#fafad2", "lightgreen" to "#90ee90", "lightpink" to "#ffb6c1",
        "lightsalmon" to "#ffa07a", "lightseagreen" to "#20b2aa", "lightskyblue" to "#87cefa", "lightslategray" to "#778899",
        "lightsteelblue" to "#b0c4de", "lightyellow" to "#ffffe0", "lime" to "#00ff00", "limegreen" to "#32cd32",
        "linen" to "#faf0e6", "maroon" to "#800000", "mediumaquamarine" to "#66cdaa", "mediumblue" to "#0000cd",
        "mediumorchid" to "#ba55d3", "mediumpurple" to "#9370db", "mediumseagreen" to "#3cb371", "mediumslateblue" to "#7b68ee",
        "mediumspringgreen" to "#00fa9a", "mediumturquoise" to "#48d1cc", "mediumvioletred" to "#c71585", "midnightblue" to "#191970",
        "mintcream" to "#f5fffa", "mistyrose" to "#ffe4e1", "moccasin" to "#ffe4b5", "navajowhite" to "#ffdead",
        "navy" to "#000080", "oldlace" to "#fdf5e6", "olive" to "#808000", "olivedrab" to "#6b8e23",
        "orange" to "#ffa500", "orangered" to "#ff4500", "orchid" to "#da70d6", "palegoldenrod" to "#eee8aa",
        "palegreen" to "#98fb98", "paleturquoise" to "#afeeee", "palevioletred" to "#db7093", "papayawhip" to "#ffefd5",
        "peachpuff" to "#ffdab9", "peru" to "#cd853f", "pink" to "#ffc0cb", "plum" to "#dda0dd",
        "powderblue" to "#b0e0e6", "purple" to "#800080", "rebeccapurple" to "#663399", "rosybrown" to "#bc8f8f",
        "royalblue" to "#4169e1", "saddlebrown" to "#8b4513", "salmon" to "#fa8072", "sandybrown" to "#f4a460",
        "seagreen" to "#2e8b57", "seashell" to "#fff5ee", "sienna" to "#a0522d", "silver" to "#c0c0c0",
        "skyblue" to "#87ceeb", "slateblue" to "#6a5acd", "slategray" to "#708090", "snow" to "#fffafa",
        "springgreen" to "#00ff7f", "steelblue" to "#4682b4", "tan" to "#d2b48c", "teal" to "#008080",
        "thistle" to "#d8bfd8", "tomato" to "#ff6347", "turquoise" to "#40e0d0", "violet" to "#ee82ee",
        "wheat" to "#f5deb3", "whitesmoke" to "#f5f5f5", "yellowgreen" to "#9acd32"
    )

    private fun parseSvgColor(raw: String, opacity: Float = 1f): Int? {
        val t = raw.trim().lowercase(Locale.ROOT)
        if (t.isEmpty() || t == "none" || t == "transparent") return null
        val normalized = EXTENDED_CSS_COLORS[t] ?: t
        val base = when {
            normalized.startsWith("#") && normalized.length == 4 -> {
                val r = normalized[1]; val g = normalized[2]; val b = normalized[3]
                runCatching { Color.parseColor("#$r$r$g$g$b$b") }.getOrNull()
            }
            normalized.startsWith("#") && normalized.length == 5 -> {
                // CSS #RGBA -> Android #AARRGGBB
                val r = normalized[1]; val g = normalized[2]; val b = normalized[3]; val a = normalized[4]
                runCatching { Color.parseColor("#$a$a$r$r$g$g$b$b") }.getOrNull()
            }
            normalized.startsWith("#") && normalized.length == 9 -> {
                // CSS #RRGGBBAA -> Android #AARRGGBB
                val rrggbb = normalized.substring(1, 7)
                val aa = normalized.substring(7, 9)
                runCatching { Color.parseColor("#$aa$rrggbb") }.getOrNull()
            }
            normalized.startsWith("rgb(") -> {
                val nums = normalized.removePrefix("rgb(").removeSuffix(")").split(",").mapNotNull { it.trim().toIntOrNull() }
                if (nums.size >= 3) Color.rgb(nums[0].coerceIn(0, 255), nums[1].coerceIn(0, 255), nums[2].coerceIn(0, 255)) else null
            }
            normalized.startsWith("rgba(") -> {
                val parts = normalized.removePrefix("rgba(").removeSuffix(")").split(",")
                if (parts.size >= 4) {
                    val r = parts[0].trim().toIntOrNull() ?: 0
                    val g = parts[1].trim().toIntOrNull() ?: 0
                    val b = parts[2].trim().toIntOrNull() ?: 0
                    val a = ((parts[3].trim().toFloatOrNull() ?: 1f) * 255f).toInt().coerceIn(0, 255)
                    Color.argb(a, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
                } else null
            }
            else -> runCatching { Color.parseColor(normalized) }.getOrNull()
        } ?: return null

        val combinedAlpha = min(255, max(0, ((Color.alpha(base) / 255f) * opacity.coerceIn(0f, 1f) * 255f).toInt()))
        return Color.argb(combinedAlpha, Color.red(base), Color.green(base), Color.blue(base))
    }

    internal fun parseSvgPath(d: String): Path {
        val path = Path()
        if (d.isBlank()) return path
        val tokens = Regex("([MmLlHhVvCcQqTtSsAaZz])|(-?\\d*\\.?\\d+(?:[eE][+-]?\\d+)?)").findAll(d).map { it.value }.toList()
        var idx = 0
        var cmd = 'M'
        var curX = 0f
        var curY = 0f
        var startX = 0f
        var startY = 0f
        var lastCtrlX = 0f
        var lastCtrlY = 0f

        fun nextFloat(): Float? {
            if (idx >= tokens.size) return null
            val v = tokens[idx].toFloatOrNull() ?: return null
            idx++
            return v
        }

        while (idx < tokens.size) {
            val tok = tokens[idx]
            if (tok.length == 1 && tok[0].isLetter()) {
                cmd = tok[0]
                idx++
                if (cmd == 'Z' || cmd == 'z') {
                    path.close()
                    curX = startX
                    curY = startY
                    continue
                }
            }
            when (cmd) {
                'M', 'm' -> {
                    val x = nextFloat() ?: break
                    val y = nextFloat() ?: break
                    val nx = if (cmd == 'm') curX + x else x
                    val ny = if (cmd == 'm') curY + y else y
                    path.moveTo(nx, ny)
                    curX = nx; curY = ny; startX = nx; startY = ny
                    cmd = if (cmd == 'm') 'l' else 'L'
                }
                'L', 'l' -> {
                    val x = nextFloat() ?: break
                    val y = nextFloat() ?: break
                    val nx = if (cmd == 'l') curX + x else x
                    val ny = if (cmd == 'l') curY + y else y
                    path.lineTo(nx, ny)
                    curX = nx; curY = ny
                }
                'H', 'h' -> {
                    val x = nextFloat() ?: break
                    val nx = if (cmd == 'h') curX + x else x
                    path.lineTo(nx, curY)
                    curX = nx
                }
                'V', 'v' -> {
                    val y = nextFloat() ?: break
                    val ny = if (cmd == 'v') curY + y else y
                    path.lineTo(curX, ny)
                    curY = ny
                }
                'C', 'c' -> {
                    val x1 = nextFloat() ?: break; val y1 = nextFloat() ?: break
                    val x2 = nextFloat() ?: break; val y2 = nextFloat() ?: break
                    val x = nextFloat() ?: break; val y = nextFloat() ?: break
                    val rel = cmd == 'c'
                    val ax1 = if (rel) curX + x1 else x1; val ay1 = if (rel) curY + y1 else y1
                    val ax2 = if (rel) curX + x2 else x2; val ay2 = if (rel) curY + y2 else y2
                    val ax = if (rel) curX + x else x; val ay = if (rel) curY + y else y
                    path.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
                    lastCtrlX = ax2; lastCtrlY = ay2; curX = ax; curY = ay
                }
                'S', 's' -> {
                    val x2 = nextFloat() ?: break; val y2 = nextFloat() ?: break
                    val x = nextFloat() ?: break; val y = nextFloat() ?: break
                    val rel = cmd == 's'
                    val ax1 = 2f * curX - lastCtrlX; val ay1 = 2f * curY - lastCtrlY
                    val ax2 = if (rel) curX + x2 else x2; val ay2 = if (rel) curY + y2 else y2
                    val ax = if (rel) curX + x else x; val ay = if (rel) curY + y else y
                    path.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
                    lastCtrlX = ax2; lastCtrlY = ay2; curX = ax; curY = ay
                }
                'Q', 'q' -> {
                    val x1 = nextFloat() ?: break; val y1 = nextFloat() ?: break
                    val x = nextFloat() ?: break; val y = nextFloat() ?: break
                    val rel = cmd == 'q'
                    val ax1 = if (rel) curX + x1 else x1; val ay1 = if (rel) curY + y1 else y1
                    val ax = if (rel) curX + x else x; val ay = if (rel) curY + y else y
                    path.quadTo(ax1, ay1, ax, ay)
                    lastCtrlX = ax1; lastCtrlY = ay1; curX = ax; curY = ay
                }
                'T', 't' -> {
                    val x = nextFloat() ?: break; val y = nextFloat() ?: break
                    val rel = cmd == 't'
                    val ax1 = 2f * curX - lastCtrlX; val ay1 = 2f * curY - lastCtrlY
                    val ax = if (rel) curX + x else x; val ay = if (rel) curY + y else y
                    path.quadTo(ax1, ay1, ax, ay)
                    lastCtrlX = ax1; lastCtrlY = ay1; curX = ax; curY = ay
                }
                'A', 'a' -> {
                    val rx = nextFloat() ?: break; val ry = nextFloat() ?: break
                    nextFloat() ?: break; nextFloat() ?: break; nextFloat() ?: break
                    val x = nextFloat() ?: break; val y = nextFloat() ?: break
                    val ax = if (cmd == 'a') curX + x else x
                    val ay = if (cmd == 'a') curY + y else y
                    if (rx > 0f && ry > 0f) {
                        val mx = (curX + ax) / 2f
                        val my = (curY + ay) / 2f
                        path.quadTo(mx, my - min(rx, ry) * 0.25f, ax, ay)
                    } else {
                        path.lineTo(ax, ay)
                    }
                    curX = ax; curY = ay
                }
                else -> idx++
            }
        }
        return path
    }
}
