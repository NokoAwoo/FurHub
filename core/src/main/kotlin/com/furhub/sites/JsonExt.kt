// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 站点适配器共用的 JSON 访问扩展（kotlinx.serialization）：
 * 全部 null-safe——字段缺失/类型不符返回 null 而不是抛异常，便于站点 API 演进时防御式解析。
 */
internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.int(key: String): Int? {
    val p = this[key] as? JsonPrimitive ?: return null
    p.contentOrNull?.let { raw ->
        raw.toIntOrNull()?.let { return it }
        raw.toDoubleOrNull()?.let { return it.toInt() }
    }
    return null
}

internal fun JsonObject.long(key: String): Long? {
    val p = this[key] as? JsonPrimitive ?: return null
    p.contentOrNull?.let { raw ->
        raw.toLongOrNull()?.let { return it }
        raw.toDoubleOrNull()?.let { return it.toLong() }
    }
    return null
}

internal fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

/** 数组字段：取其中每个 JSON object，忽略非 object 元素。 */
internal fun JsonObject.objArray(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

/** 字符串数组字段。 */
internal fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

/** 对象字段。 */
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
