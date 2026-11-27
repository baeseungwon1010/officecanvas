package io.github.baeseungwon1010.officecanvas.hwpx

/** Elements by identity (what a set over an IdentityHashMap did). */
internal class ElementSet {
    private val ids = HashSet<Long>()
    operator fun contains(e: HwpxElement) = e.serial in ids
    operator fun plusAssign(e: HwpxElement) { ids += e.serial }
}

/** A value for each element, by identity (java.util.IdentityHashMap). */
internal class ElementMap<V : Any> {
    private val values = HashMap<Long, V>()
    operator fun get(e: HwpxElement): V? = values[e.serial]
    operator fun set(e: HwpxElement, v: V) { values[e.serial] = v }
    operator fun contains(e: HwpxElement) = e.serial in values
}
