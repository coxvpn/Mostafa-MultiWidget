package android.widget

import android.content.Context
import android.view.View

open class TextView(context: Context) : View(context) {
    var text: CharSequence = ""
    var textSize: Float = 14f
    var gravity: Int = 0
    var maxLines: Int = 1
    var isAllCaps: Boolean = false
    val typeface: android.graphics.Typeface? = null
    fun setTextColor(color: Int) {}
    fun setTypeface(tf: android.graphics.Typeface?, style: Int) {}
    fun setOnClickListener(listener: ((View) -> Unit)?) {}
}

open class Button(context: Context) : TextView(context) {
    var background: Any? = null
}

open class LinearLayout(context: Context) : View(context) {
    var orientation: Int = VERTICAL
    var gravity: Int = 0
    fun addView(child: View) {}
    fun addView(child: View, params: LayoutParams) {}
    fun addView(child: View, index: Int) {}
    fun removeAllViews() {}
    fun removeView(child: View) {}

    class LayoutParams(val width: Int, val height: Int, val weight: Float = 0f) {
        var topMargin: Int = 0
        var marginStart: Int = 0
        var marginEnd: Int = 0
        companion object {
            const val MATCH_PARENT = -1
            const val WRAP_CONTENT = -2
        }
    }

    companion object {
        const val VERTICAL = 1
        const val HORIZONTAL = 0
    }
}

class Toast {
    fun show() {}
    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1
        fun makeText(context: Context, resId: Int, duration: Int): Toast = Toast()
        fun makeText(context: Context, text: CharSequence, duration: Int): Toast = Toast()
    }
}
