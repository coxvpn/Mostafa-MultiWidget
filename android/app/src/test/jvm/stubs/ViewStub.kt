package android.view

import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas

object Gravity {
    const val CENTER = 17
    const val CENTER_HORIZONTAL = 1
    const val END = 8388613
    const val RIGHT = 5
}

open class View(val context: Context) {
    var layoutParams: Any? = null
    var visibility: Int = VISIBLE
    var alpha: Float = 1f
    var layoutDirection: Int = 0
    var elevation: Float = 0f
    val width: Int get() = 300
    val height: Int get() = 300
    open val resources: Resources get() = context.resources

    fun invalidate() {}
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {}
    fun setBackgroundResource(resId: Int) {}
    fun setBackgroundColor(color: Int) {}
    open fun onDraw(canvas: Canvas) {}
    fun post(action: Runnable): Boolean { action.run(); return true }

    companion object {
        const val VISIBLE = 0
        const val GONE = 8
        const val LAYOUT_DIRECTION_LTR = 0
        const val LAYOUT_DIRECTION_RTL = 1
    }
}
