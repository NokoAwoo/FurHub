// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import java.io.File

/**
 * 翻译结果缓存：进程内 LRU（热数据，容量 [DEFAULT_MEMORY_CAPACITY]）
 * + 可选磁盘持久化（容量 [DEFAULT_PERSIST_CAPACITY]，重启后可命中，避免重复花 API 费用）。
 *
 * 磁盘文件格式（JSON 数组，UTF-8）：
 * ```
 * [{"k":"<sha256(providerId|target|text)>","v":"译文","t":<lastUsedEpochMillis>}]
 * ```
 * - key 与内存缓存完全一致（sha256(providerId|target|text)）；
 * - `t` 为最近使用时间，超过上限时淘汰最旧的条目；
 * - 文件不存在时正常从空缓存开始；文件损坏/格式不符时整体忽略并重建；
 * - 写盘节流：距上次写盘超过 [flushIntervalMs] 或累计 [DEFAULT_MAX_PENDING_WRITES] 条变更才写，
 *   写失败（只读/权限/磁盘满）静默忽略，绝不影响翻译主流程。
 *
 * 线程安全：内存 LRU 与磁盘索引分别加锁，可被并发 translate 安全调用。
 */
internal class TranslationCache(
    private val cacheFile: File?,
    private val memoryCapacity: Int = DEFAULT_MEMORY_CAPACITY,
    private val persistCapacity: Int = DEFAULT_PERSIST_CAPACITY,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val maxPendingWrites: Int = DEFAULT_MAX_PENDING_WRITES,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    companion object {
        /** 进程内缓存条数上限。 */
        const val DEFAULT_MEMORY_CAPACITY = 1000

        /** 磁盘缓存条数上限（超出按 lastUsed 淘汰最旧）。 */
        const val DEFAULT_PERSIST_CAPACITY = 500

        /** 两次写盘的最小间隔（毫秒）。 */
        const val DEFAULT_FLUSH_INTERVAL_MS = 2_000L

        /** 累计多少条变更后强制写盘。 */
        const val DEFAULT_MAX_PENDING_WRITES = 10

        /** 安全上限：超过该大小的缓存文件直接忽略，避免损坏文件占满内存。 */
        private const val MAX_CACHE_FILE_BYTES = 16L * 1024 * 1024
    }

    private class DiskEntry(var value: String, var lastUsed: Long)

    private val memory = LruCache(memoryCapacity)
    private val lock = Any()

    /** 受 [lock] 保护的磁盘索引（按 lastUsed 作为淘汰依据）。 */
    private val disk = LinkedHashMap<String, DiskEntry>()
    private var dirty = false
    private var pendingWrites = 0
    private var lastFlushAt = 0L

    init {
        loadFromDisk()
    }

    // ---------------------------------------------------------------- 读写

    /** 先查内存 LRU，再回退磁盘索引（启动加载后一般内存都能命中）。命中会刷新 lastUsed。 */
    fun get(key: String): String? {
        val memoryHit = memory.get(key)
        if (memoryHit != null) {
            synchronized(lock) { disk[key]?.lastUsed = clock() }
            return memoryHit
        }
        val diskHit = synchronized(lock) {
            val entry = disk[key] ?: return@synchronized null
            entry.lastUsed = clock()
            entry.value
        } ?: return null
        memory.put(key, diskHit)
        return diskHit
    }

    /** 写入一条译文：更新内存 LRU 与磁盘索引，并按上限淘汰最旧条目。 */
    fun put(key: String, value: String) {
        memory.put(key, value)
        synchronized(lock) {
            val now = clock()
            val existing = disk[key]
            if (existing != null) {
                existing.value = value
                existing.lastUsed = now
            } else {
                disk[key] = DiskEntry(value, now)
                trimLocked()
            }
            dirty = true
            pendingWrites++
        }
    }

    fun memoryCount(): Int = memory.size()

    internal fun persistedCount(): Int = synchronized(lock) { disk.size }

    internal fun containsPersisted(key: String): Boolean = synchronized(lock) { disk.containsKey(key) }

    /** 清空内存与磁盘索引（磁盘文件重写为空数组）。 */
    fun clear() {
        memory.clear()
        synchronized(lock) {
            disk.clear()
            dirty = cacheFile != null
            pendingWrites = 0
            lastFlushAt = 0L
        }
        flushNow()
    }

    // ---------------------------------------------------------------- 写盘（节流）

    /** 每次成功翻译后调用：满足节流条件才真正写盘。 */
    fun flushIfDue() {
        runCatching {
            synchronized(lock) {
                if (!dirty) return
                val now = clock()
                val due = lastFlushAt == 0L ||
                    now - lastFlushAt >= flushIntervalMs ||
                    pendingWrites >= maxPendingWrites
                if (!due) return
                writeLocked(now)
            }
        }
    }

    /** 立即写盘（测试与退出前可用）。 */
    fun flushNow() {
        runCatching {
            synchronized(lock) {
                if (dirty) writeLocked(clock())
            }
        }
    }

    private fun writeLocked(now: Long) {
        val file = cacheFile
        if (file == null) {
            dirty = false
            pendingWrites = 0
            return
        }
        try {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val json = buildJsonArray {
                for ((key, entry) in disk) {
                    addJsonObject {
                        put("k", key)
                        put("v", entry.value)
                        put("t", entry.lastUsed)
                    }
                }
            }.toString()
            writeAtomically(file, json)
            dirty = false
            pendingWrites = 0
            lastFlushAt = now
        } catch (_: Exception) {
            // 只读/权限/磁盘满等：静默忽略，保留 dirty 下次再试（仍遵守节流间隔）
            lastFlushAt = now
        }
    }

    /** 先写临时文件再重命名，降低进程中断把缓存文件写坏的概率。 */
    private fun writeAtomically(file: File, text: String) {
        val parent = file.parentFile ?: File(".")
        val tmp = File(parent, file.name + ".tmp")
        try {
            tmp.writeText(text, Charsets.UTF_8)
            if (tmp.renameTo(file)) return
            // 重命名失败（目标存在 / 文件系统限制）时退化为直接覆盖
            file.writeText(text, Charsets.UTF_8)
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    // ---------------------------------------------------------------- 加载

    private fun loadFromDisk() {
        val file = cacheFile ?: return
        try {
            if (!file.isFile) return
            val length = file.length()
            if (length <= 0L || length > MAX_CACHE_FILE_BYTES) return
            val root = runCatching { AppJson.parseToJsonElement(file.readText(Charsets.UTF_8)) }
                .getOrNull() as? JsonArray ?: return

            val parsed = ArrayList<Pair<String, DiskEntry>>()
            for (element in root) {
                val obj = element as? JsonObject ?: continue
                val key = (obj["k"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: continue
                val value = (obj["v"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?: continue
                val lastUsed = (obj["t"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
                parsed += key to DiskEntry(value, lastUsed)
            }
            if (parsed.isEmpty()) return

            // 按最近使用时间升序装载；超过上限只保留最新的 persistCapacity 条
            parsed.sortBy { it.second.lastUsed }
            val keep = if (parsed.size > persistCapacity) {
                parsed.takeLast(persistCapacity)
            } else {
                parsed
            }
            synchronized(lock) {
                disk.clear()
                for ((key, entry) in keep) {
                    disk[key] = entry
                    memory.put(key, entry.value)
                }
                dirty = false
                pendingWrites = 0
                // 下一次有新的翻译成功时尽快落盘（不因为刚刚加载而空转写盘）
                lastFlushAt = 0L
            }
        } catch (_: Exception) {
            // 文件损坏/读取失败：忽略，从空缓存开始（后续成功翻译会重建文件）
        }
    }

    private fun trimLocked() {
        while (disk.size > persistCapacity) {
            var oldestKey: String? = null
            var oldestAt = Long.MAX_VALUE
            for ((key, entry) in disk) {
                if (entry.lastUsed < oldestAt) {
                    oldestAt = entry.lastUsed
                    oldestKey = key
                }
            }
            val removeKey = oldestKey ?: break
            disk.remove(removeKey)
        }
    }

    /** 简单线程安全的 LRU（accessOrder=true）。 */
    private class LruCache(private val capacity: Int) {
        private val map = object : LinkedHashMap<String, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > capacity
        }

        @Synchronized
        fun get(key: String): String? = map[key]

        @Synchronized
        fun put(key: String, value: String) {
            map[key] = value
        }

        @Synchronized
        fun size(): Int = map.size

        @Synchronized
        fun clear() = map.clear()
    }
}
