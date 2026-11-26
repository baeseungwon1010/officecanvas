package io.github.baeseungwon1010.officecanvas.base

/** A map keeping the [max] most recently used entries (what an access-ordered LinkedHashMap with removeEldestEntry does). */
internal class LruMap<K, V>(private val max: Int) {
    private val m: MutableMap<K, V> = LinkedHashMap()

    operator fun get(key: K): V? {
        val v = m.remove(key) ?: return null
        m[key] = v
        return v
    }

    operator fun set(key: K, value: V) {
        m.remove(key)
        m[key] = value
        if (m.size > max) m.remove(m.keys.first())
    }

    fun clear() = m.clear()
}
