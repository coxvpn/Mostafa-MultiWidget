package app.myipwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import java.util.Locale

/**
 * A small line chart of a list of numbers (the oldest first), with the highest and lowest value written on it.
 * [points] may contain nulls: a missing day keeps its place on the time axis
 * and breaks the line, instead of the recorded days being compressed together.
 */
class LineChart(context: Context) : View(context) {
    var values: List<Double> = emptyList()
        set(value) { field = value; points = value; }
    var points: List<Double?> = emptyList()
        set(value) { field = value; invalidate() }
    var lineColor: Int = 0xFF8AB4F8.toInt()
    var textColor: Int = 0xFF888888.toInt()

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * density }

    override fun onDraw(canvas: Canvas) {
        val present = points.filterNotNull()
        if (present.size < 2 || points.size < 2) return
        val left = 8f * density
        val right = width - 8f * density
        val top = 18f * density
        val bottom = height - 8f * density
        val low = present.min()
        val high = present.max()
        val span = if (high - low < 1e-9) 1.0 else high - low
        fun x(i: Int) = left + (right - left) * i / (points.size - 1)
        fun y(v: Double) = (bottom - (bottom - top) * ((v - low) / span)).toFloat()

        line.color = lineColor
        fill.color = (lineColor and 0x00FFFFFF) or 0x22000000
        dot.color = lineColor

        // one run of consecutive present points at a time; a gap breaks both
        // the line and the filled area under it
        var i = 0
        while (i < points.size) {
            if (points[i] == null) { i++; continue }
            var end = i
            while (end + 1 < points.size && points[end + 1] != null) end++
            if (end == i) {
                canvas.drawCircle(x(i), y(points[i]!!), 3f * density, dot)
            } else {
                val path = Path()
                for (j in i..end) {
                    if (j == i) path.moveTo(x(j), y(points[j]!!)) else path.lineTo(x(j), y(points[j]!!))
                }
                val area = Path(path).apply { lineTo(x(end), bottom); lineTo(x(i), bottom); close() }
                canvas.drawPath(area, fill)
                canvas.drawPath(path, line)
            }
            i = end + 1
        }
        val lastIndex = points.indexOfLast { it != null }
        canvas.drawCircle(x(lastIndex), y(points[lastIndex]!!), 4f * density, dot)

        label.color = textColor
        label.textAlign = Paint.Align.LEFT
        canvas.drawText(String.format(Locale.US, "%,d", high.toLong()), left, top - 5f * density, label)
        canvas.drawText(String.format(Locale.US, "%,d", low.toLong()), left, height - 1f * density, label)
    }
}
