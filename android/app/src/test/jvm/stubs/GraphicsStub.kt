package android.graphics

class Canvas {
    fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {}
    fun drawPath(path: Path, paint: Paint) {}
    fun drawText(text: String, x: Float, y: Float, paint: Paint) {}
    fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, paint: Paint) {}
    fun save(): Int = 0
    fun restore() {}
    fun rotate(degrees: Float, px: Float, py: Float) {}
}

class Paint(flags: Int = 0) {
    var color: Int = 0
    var style: Style = Style.FILL
    var strokeWidth: Float = 1f
    var textSize: Float = 12f
    var textAlign: Align = Align.LEFT
    var isFakeBoldText: Boolean = false
    enum class Style { FILL, STROKE }
    enum class Align { LEFT, CENTER, RIGHT }
    companion object { const val ANTI_ALIAS_FLAG = 1 }
}

class Path {
    constructor()
    constructor(src: Path)
    fun moveTo(x: Float, y: Float) {}
    fun lineTo(x: Float, y: Float) {}
    fun close() {}
}

class Typeface {
    companion object { const val BOLD = 1; const val NORMAL = 0 }
}

object Color {
    const val GRAY = -7829368
    fun parseColor(text: String): Int = 0
}
