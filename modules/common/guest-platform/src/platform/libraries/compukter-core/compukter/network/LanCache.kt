/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package compukter.network

private class Resolved(
    val key: String,
    val record: ByteArray,
    val peer: Long,
    val ip: Int,
    val token: Int,
    val created: Long,
) {
    var until = created + 200L
    var confirmed = -1L
    var next: Resolved? = null

    fun answer(request: ScanRequest): Boolean {
        request.resolved(record, peer, ip, token)
        return true
    }

    fun matches(mac: Long, address: Int, binding: Int): Boolean = peer == mac && ip == address && token == binding

    fun feedback(submitted: Long, now: Long, accepted: Boolean) {
        if (submitted < created || now >= until) return
        if (accepted) {
            // A receipt proves reachability, but a rename hint may have been lost.
            confirmed = now
            val limit = created + 2400L
            val renewed = now + 1200L
            until = if (renewed < limit) renewed else limit
        } else if (confirmed < submitted) {
            // Let the next caller rediscover. Never resend uncertain work here.
            until = now
        }
    }
}

/** Positive LAN lookups shared by discovery and delivery on one link. */
internal class LanCache {
    private val cache = HashMap<String, Resolved>()
    // Delivery receipts carry no name. Index service aliases by the remote
    // address and binding, checking the complete identity on every hit.
    private val bindings = arrayOfNulls<Resolved>(64)

    private fun bucket(ip: Int, token: Int): Int = (ip * 31 + token) and (bindings.size - 1)

    fun feedback(peer: Long, ip: Int, token: Int, submitted: Long, now: Long, accepted: Boolean) {
        var entry = bindings[bucket(ip, token)]
        while (entry != null) {
            if (entry.matches(peer, ip, token)) entry.feedback(submitted, now, accepted)
            entry = entry.next
        }
    }

    // Only the pinned key needs a fresh probe. A newer reply or receipt wins.
    fun contactMissed(key: String, start: Long, now: Long) {
        cache[key]?.feedback(start, now, false)
    }

    fun invalidate(peer: Long) {
        if (cache.isEmpty()) return
        for (entry in cache.values) if (entry.peer == peer) entry.until = 0L
    }

    fun clear() {
        if (cache.isEmpty()) return
        cache.clear()
        for (i in 0 until bindings.size) bindings[i] = null
    }

    private fun forget(entry: Resolved) {
        cache.remove(entry.key)
        if (entry.token == 0) return
        val slot = bucket(entry.ip, entry.token)
        var previous: Resolved? = null
        var current = bindings[slot]
        while (current != null) {
            if (current === entry) {
                if (previous == null) bindings[slot] = current.next else previous.next = current.next
                return
            }
            previous = current
            current = current.next
        }
    }

    fun remember(key: String, record: ByteArray, peer: Long, ip: Int, token: Int, now: Long) {
        val entry = Resolved(key, record, peer, ip, token, now)
        val prior = cache[key]
        if (prior != null) forget(prior)
        if (cache.size >= 256) {
            // Prefer expired records, then the one with least lifetime left.
            var oldest: Resolved? = null
            for (candidate in cache.values) {
                if (oldest == null || candidate.until < oldest.until) oldest = candidate
                if (candidate.until <= now) break
            }
            if (oldest != null) forget(oldest)
        }
        cache[key] = entry
        if (entry.token == 0) return
        val slot = bucket(entry.ip, entry.token)
        entry.next = bindings[slot]
        bindings[slot] = entry
    }

    fun fresh(key: String, now: Long): Boolean {
        val hit = cache[key] ?: return false
        return now < hit.until
    }

    fun answer(key: String, request: ScanRequest, now: Long): Boolean {
        val hit = cache[key] ?: return false
        if (now >= hit.until) {
            forget(hit)
            return false
        }
        return hit.answer(request)
    }
}
