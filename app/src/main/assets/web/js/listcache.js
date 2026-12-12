// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* listcache.js — 列表视图状态缓存：返回详情/画师时瞬间恢复数据、页码与筛选，配合 router 的滚动位置恢复 */

const cache = new Map();
const MAX_ENTRIES = 24;

export function listKey(name, params = {}) {
  return `${name}:${JSON.stringify(params || {})}`;
}

export function getList(key) {
  return cache.get(key) || null;
}

export function setList(key, data) {
  if (!key || !data) return;
  cache.delete(key);
  cache.set(key, { ...data, savedAt: Date.now() });
  while (cache.size > MAX_ENTRIES) {
    const first = cache.keys().next().value;
    cache.delete(first);
  }
}

export function patchList(key, patch) {
  const cur = cache.get(key);
  if (!cur) return;
  cache.set(key, { ...cur, ...patch, savedAt: Date.now() });
}

export function clearList(key) { cache.delete(key); }
export function clearAll() { cache.clear(); }
export const listCacheSize = () => cache.size;
