// Minimal Android stubs so the pure logic of the app compiles and runs on a
// plain JVM (no emulator, no Android SDK). Only the surface the compiled
// files touch is provided. These live outside src/test/java on purpose, so
// Gradle's unit-test source set never sees them.
package android.content

import android.content.res.Resources

open class Context {
    open val applicationContext: Context get() = this
    open val resources: Resources get() = Resources()
    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        FakeSharedPreferences.forName(name)
    open fun getString(resId: Int, vararg args: Any?): String = "string#$resId"
    open fun obtainStyledAttributes(attrs: IntArray): android.content.res.TypedArray =
        android.content.res.TypedArray()
    @Suppress("UNCHECKED_CAST")
    open fun <T> getSystemService(cls: Class<T>): T? = null

    companion object { const val MODE_PRIVATE = 0 }
}

interface SharedPreferences {
    fun getString(key: String, def: String?): String?
    fun getLong(key: String, def: Long): Long
    fun getInt(key: String, def: Int): Int
    fun getFloat(key: String, def: Float): Float
    fun getBoolean(key: String, def: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putLong(key: String, value: Long): Editor
        fun putInt(key: String, value: Int): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** In-memory SharedPreferences; one instance per name, like Android. */
class FakeSharedPreferences : SharedPreferences {
    val values = HashMap<String, Any?>()

    override fun getString(key: String, def: String?) = values[key] as? String ?: def
    override fun getLong(key: String, def: Long) = (values[key] as? Number)?.toLong() ?: def
    override fun getInt(key: String, def: Int) = (values[key] as? Number)?.toInt() ?: def
    override fun getFloat(key: String, def: Float) = (values[key] as? Number)?.toFloat() ?: def
    override fun getBoolean(key: String, def: Boolean) = values[key] as? Boolean ?: def
    override fun contains(key: String) = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = ArrayList<() -> Unit>()
        override fun putString(key: String, value: String?) = apply { pending.add { values[key] = value } }
        override fun putLong(key: String, value: Long) = apply { pending.add { values[key] = value } }
        override fun putInt(key: String, value: Int) = apply { pending.add { values[key] = value } }
        override fun putFloat(key: String, value: Float) = apply { pending.add { values[key] = value } }
        override fun putBoolean(key: String, value: Boolean) = apply { pending.add { values[key] = value } }
        override fun remove(key: String) = apply { pending.add { values.remove(key) } }
        override fun clear() = apply { pending.add { values.clear() } }
        override fun apply() = pending.forEach { it() }
        override fun commit(): Boolean { apply(); return true }
    }

    companion object {
        private val byName = HashMap<String, FakeSharedPreferences>()
        fun forName(name: String): FakeSharedPreferences = byName.getOrPut(name) { FakeSharedPreferences() }
        fun resetAll() = byName.values.forEach { it.values.clear() }
    }
}
