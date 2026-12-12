// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* api.js — 统一 fetch 封装：超时 / 重试 / 结构化错误 */

/** 后端服务与前端同源，全部使用相对根路径 */
const BASE = '';

export class ApiError extends Error {
  constructor(message, { status = 0, code = 'unknown' } = {}) {
    super(message || '请求失败');
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
  get isNetwork() { return this.status === 0; }
  get isAbort() { return this.code === 'abort'; }
}

const DEFAULT_TIMEOUT = 15000;

function withQuery(path, params) {
  if (!params) return path;
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === null || v === '') continue;
    q.set(k, String(v));
  }
  const s = q.toString();
  return s ? `${path}?${s}` : path;
}

/**
 * 底层请求。
 * @param {string} path 以 / 开头
 * @param {{method?:string, body?:any, timeout?:number, retries?:number, signal?:AbortSignal}} opts
 */
export async function request(path, opts = {}) {
  const { method = 'GET', body, timeout = DEFAULT_TIMEOUT, retries = 0, signal } = opts;
  let lastErr;
  const attempts = method === 'GET' ? retries + 1 : 1;
  for (let i = 0; i < attempts; i++) {
    if (signal?.aborted) throw new ApiError('请求已取消', { code: 'abort' });
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort('timeout'), timeout);
    const onAbort = () => ctrl.abort('abort');
    signal?.addEventListener('abort', onAbort, { once: true });
    let res;
    try {
      res = await fetch(BASE + path, {
        method,
        headers: body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: ctrl.signal,
        cache: 'no-store',
        credentials: 'same-origin',
      });
    } catch (e) {
      clearTimeout(timer);
      signal?.removeEventListener('abort', onAbort);
      if (signal?.aborted) throw new ApiError('请求已取消', { code: 'abort' });
      if (e?.name === 'AbortError') lastErr = new ApiError('请求超时，请检查网络后重试', { status: 0, code: 'timeout' });
      else lastErr = new ApiError('网络连接失败，请检查网络', { status: 0, code: 'network' });
      if (i < attempts - 1) { await new Promise((r) => setTimeout(r, 400)); continue; }
      throw lastErr;
    }
    clearTimeout(timer);
    signal?.removeEventListener('abort', onAbort);

    if (!res.ok) {
      let payload = null;
      try { payload = await res.json(); } catch { /* 非 JSON */ }
      const message = payload?.message || payload?.error || `请求失败（${res.status}）`;
      lastErr = new ApiError(message, { status: res.status, code: payload?.error || 'http_' + res.status });
      if (res.status >= 500 && i < attempts - 1) { await new Promise((r) => setTimeout(r, 500)); continue; }
      throw lastErr;
    }
    const ct = res.headers.get('content-type') || '';
    if (!ct.includes('json')) return res;
    return res.json();
  }
  throw lastErr || new ApiError('请求失败');
}

export const api = {
  ping: () => request('/api/ping', { timeout: 4000 }),

  sites: () => request('/api/sites'),

  getConfig: () => request('/api/config'),
  putConfig: (config) => request('/api/config', { method: 'PUT', body: config }),

  feed: ({ site = 'all', mode = 'hot', period = 'week', tag = '', page = 1, limit = 30 } = {}) =>
    request('/api/feed' + '?' + new URLSearchParams(Object.entries({ site, mode, period, ...(tag ? { tag } : {}), page, limit }).map(([k, v]) => [k, String(v)])), { retries: 1 }),

  search: ({ q = '', sites = '', order = 'relevance', page = 1, limit = 24 } = {}) =>
    request(withQuery('/api/search', { q, sites, order, page, limit }), { retries: 1 }),

  post: ({ site, id }) => request(withQuery('/api/post', { site, id }), { retries: 1 }),

  artist: ({ site, name, page = 1 }) => request(withQuery('/api/artist', { site, name, page }), { retries: 1 }),

  novels: ({ site = 'all', q = '', page = 1, limit = 24 } = {}) =>
    request(withQuery('/api/novels', { site, q, page, limit }), { retries: 1 }),

  novel: ({ site, id }) => request(withQuery('/api/novel', { site, id }), { retries: 1 }),

  tags: ({ site = '', q = '' } = {}) => request(withQuery('/api/tags', { site, q }), { retries: 0 }),

  following: ({ site = 'all', page = 1, limit = 30 } = {}) => request(withQuery('/api/following', { site, page, limit }), { retries: 1 }),

  authStatus: () => request('/api/auth/status'),

  login: ({ site, username, password }) => request('/api/auth/login', { method: 'POST', body: { site, username, password }, timeout: 20000 }),
  saveCookie: ({ site, cookie, extra }) => request('/api/auth/cookie', { method: 'POST', body: { site, cookie, extra }, timeout: 20000 }),
  logout: ({ site }) => request('/api/auth/logout', { method: 'POST', body: { site } }),

  favorites: () => request('/api/favorites'),
  addFavorite: (item) => request('/api/favorites', { method: 'POST', body: { item } }),
  removeFavorite: ({ site, id }) => request(withQuery('/api/favorites', { site, id }), { method: 'DELETE' }),

  history: () => request('/api/history'),
  addHistory: (item) => request('/api/history', { method: 'POST', body: { item }, timeout: 8000 }),

  providers: () => request('/api/translate/providers'),
  translate: ({ texts, target, providerId, signal }) =>
    request('/api/translate', { method: 'POST', body: { texts, target, providerId }, timeout: 45000, signal }),
  translateTest: ({ providerId }) => request('/api/translate/test', { method: 'POST', body: { providerId }, timeout: 20000 }),

  random: ({ site = 'all' } = {}) => request(withQuery('/api/random', { site }), { retries: 1 }),

  debugLogs: () => request('/api/debug/logs', { timeout: 6000 }),

  getAction: ({ site, id }) => request(withQuery('/api/action', { site, id }), { timeout: 12000 }),
  interact: ({ site, id, action }) => request('/api/action', { method: 'POST', body: { site, id, action }, timeout: 20000 }),

  resetMock: () => request('/api/_reset', { method: 'POST' }),
};

/** 图片代理地址：契约里已返回相对 /img 地址，这里只做兜底 */
export function imgUrl(u) {
  if (!u) return '';
  if (u.startsWith('/img')) return u;
  return u;
}

/** 详情大图（ImageRef） */
export function refUrl(ref, quality = 'sample') {
  if (!ref) return '';
  return ref[quality] || ref.sample || ref.full || ref.thumbnail || '';
}
