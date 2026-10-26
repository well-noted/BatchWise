package io.github.wellnoted.batchwise.data

import java.util.concurrent.atomic.AtomicLong

/**
 * A value worked out from the database once and kept until [invalidate].
 *
 * A load that overlaps an invalidation is returned but not kept, so a reader
 * that started before a write never caches what it read. [Store] invalidates
 * inside the write and again once the write's transaction has ended, which
 * covers readers that saw the rows from before the commit.
 */
class Cached<T>(private val load: () -> T) {
    private class Kept<T>(val at: Long, val value: T)

    private val version = AtomicLong()
    @Volatile private var kept: Kept<T>? = null

    fun get(): T {
        val v = version.get()
        kept?.let { if (it.at == v) return it.value }
        val value = load()
        if (version.get() == v) kept = Kept(v, value)
        return value
    }

    fun invalidate() {
        version.incrementAndGet()
        kept = null
    }
}
