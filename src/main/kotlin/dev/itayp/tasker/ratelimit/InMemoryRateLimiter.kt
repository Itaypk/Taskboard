package dev.itayp.tasker.ratelimit

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Sliding-window log rate limiter backed by an in-memory ConcurrentHashMap.
 *
 * Good enough for a single-instance deployment. Swap for a Redis-backed
 * implementation (same RateLimiter interface) when running multiple replicas
 * or when limits need to survive a restart.
 *
 * A key is forgotten once its window has passed, so callers may key by something a stranger picks
 * (an IP, a host name) without the map growing forever.
 */
class InMemoryRateLimiter(
    private val limit: Int,
    private val windowMillis: Long,
) : RateLimiter {

    private val buckets = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val lastSweep = AtomicLong(System.currentTimeMillis())

    /** How many keys are held in memory, for tests. */
    internal val trackedKeys: Int get() = buckets.size

    override fun tryConsume(key: String): Boolean {
        val now = System.currentTimeMillis()
        sweep(now)
        var allowed = false
        // compute is atomic per key, so a sweep can't drop a bucket that is being counted in.
        buckets.compute(key) { _, existing ->
            val bucket = (existing ?: ArrayDeque()).also { dropExpired(it, now) }
            if (bucket.size < limit) {
                bucket.addLast(now)
                allowed = true
            }
            bucket.takeIf { it.isNotEmpty() }
        }
        return allowed
    }

    /** Once per window, forgets the keys that haven't been used within it. */
    private fun sweep(now: Long) {
        val last = lastSweep.get()
        if (now - last < windowMillis || !lastSweep.compareAndSet(last, now)) return
        buckets.keys.forEach { key ->
            buckets.computeIfPresent(key) { _, bucket ->
                dropExpired(bucket, now)
                bucket.takeIf { it.isNotEmpty() }
            }
        }
    }

    private fun dropExpired(bucket: ArrayDeque<Long>, now: Long) {
        while (bucket.isNotEmpty() && bucket.first() <= now - windowMillis) bucket.removeFirst()
    }
}
