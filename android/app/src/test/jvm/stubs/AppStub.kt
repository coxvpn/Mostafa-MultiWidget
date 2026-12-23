package android.app

import android.content.Context
import android.view.View

open class Activity : Context() {
    var isFinishing: Boolean = false
    var isDestroyed: Boolean = false
    fun runOnUiThread(action: Runnable) = action.run()
}

class AlertDialog {
    var isShowing: Boolean = true
    fun show() { isShowing = true }
    fun dismiss() { isShowing = false }
    fun setOnDismissListener(listener: (() -> Unit)?) {}

    class Builder(private val context: Context) {
        fun setTitle(title: String): Builder = this
        fun setTitle(titleRes: Int): Builder = this
        fun setView(view: View): Builder = this
        fun setPositiveButton(textRes: Int, listener: Any?): Builder = this
        fun setNegativeButton(textRes: Int, listener: Any?): Builder = this
        fun setNeutralButton(text: String, listener: Any?): Builder = this
        fun create(): AlertDialog = AlertDialog()
        fun show(): AlertDialog = AlertDialog().apply { show() }
    }
}
