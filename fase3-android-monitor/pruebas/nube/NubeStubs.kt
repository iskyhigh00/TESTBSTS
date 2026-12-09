package android.content
interface SharedPreferences {
    interface Editor {
        fun putString(k: String, v: String?): Editor
        fun putLong(k: String, v: Long): Editor
        fun putBoolean(k: String, v: Boolean): Editor
        fun remove(k: String): Editor
        fun clear(): Editor
        fun apply()
    }
    fun getString(k: String, d: String?): String?
    fun getLong(k: String, d: Long): Long
    fun getBoolean(k: String, d: Boolean): Boolean
    fun contains(k: String): Boolean
    val all: Map<String, Any?>
    fun edit(): Editor
}
class MemPrefs : SharedPreferences {
    val m = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun getString(k: String, d: String?) = (m[k] as? String) ?: d
    override fun getLong(k: String, d: Long) = (m[k] as? Long) ?: d
    override fun getBoolean(k: String, d: Boolean) = (m[k] as? Boolean) ?: d
    override fun contains(k: String) = m.containsKey(k)
    override val all: Map<String, Any?> get() = HashMap(m)
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val ops = ArrayList<() -> Unit>()
        override fun putString(k: String, v: String?) = apply { ops.add { if (v == null) m.remove(k) else m[k] = v } }
        override fun putLong(k: String, v: Long) = apply { ops.add { m[k] = v } }
        override fun putBoolean(k: String, v: Boolean) = apply { ops.add { m[k] = v } }
        override fun remove(k: String) = apply { ops.add { m.remove(k) } }
        override fun clear() = apply { ops.add { m.clear() } }
        override fun apply() { ops.forEach { it() } }
    }
}
abstract class Context {
    companion object { const val MODE_PRIVATE = 0 }
    private val store = HashMap<String, MemPrefs>()
    fun getSharedPreferences(n: String, mode: Int): SharedPreferences = store.getOrPut(n) { MemPrefs() }
    val filesDir: java.io.File by lazy { java.nio.file.Files.createTempDirectory("billmon-test").toFile() }
}
