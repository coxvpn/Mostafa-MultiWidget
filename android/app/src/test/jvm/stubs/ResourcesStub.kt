package android.content.res

import android.util.DisplayMetrics

class Resources {
    val displayMetrics: DisplayMetrics = DisplayMetrics()
}

class TypedArray {
    fun getColor(index: Int, defValue: Int): Int = defValue
    fun recycle() {}
}
