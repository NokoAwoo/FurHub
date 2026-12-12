// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* store.js — 全局状态 / 配置 / 主题 / 收藏 */
import { api, imgUrl } from './api.js';
import { store, hexA, clamp } from './util.js';

const listeners = new Map();
export function on(evt, fn) {
  if (!listeners.has(evt)) listeners.set(evt, new Set());
  listeners.get(evt).add(fn);
  return () => listeners.get(evt)?.delete(fn);
}
export function emit(evt, detail) {
  for (const fn of listeners.get(evt) || []) { try { fn(detail); } catch (e) { console.error('[store] listener error', evt, e); } }
}

export const state = {
  ready: false,
  mode: 'mock',
  version: '0.1.0',
  sites: [],
  siteMap: {},
  config: null,
  auth: {},
  favorites: [],
  favKeys: new Set(),
  providers: [],
};

const DEFAULT_CONFIG = {
  enabledSites: [],
  showNsfw: true,
  blurNsfw: false,
  blacklistTags: [],
  furryOnly: true,
  theme: 'dark',
  accent: '#22d3ee',
  targetLang: 'zh-CN',
  readerFontScale: 1,
  auth: {},
  aiProviders: [],
  activeProviderId: undefined,
  imageQuality: 'thumb',
};

let saveTimer = null;
let saving = false;
let lastSavedAt = 0;
let lastAuthRefresh = 0;
let sessionRefreshPromise = null;

/** 启动引导：并行拉取基础数据 */
export async function bootstrap() {
  const [pingR, sitesR, configR, authR, favR] = await Promise.allSettled([
    api.ping(), api.sites(), api.getConfig(), api.authStatus(), api.favorites(),
  ]);
  if (sitesR.status === 'fulfilled') {
    state.sites = sitesR.value.sites || [];
    state.siteMap = Object.fromEntries(state.sites.map((s) => [s.id, s]));
  } else {
    throw sitesR.reason;
  }
  if (configR.status === 'fulfilled') {
    state.config = { ...DEFAULT_CONFIG, ...(configR.value.config || {}) };
    if (!state.config.enabledSites?.length) state.config.enabledSites = state.sites.map((s) => s.id);
  } else {
    state.config = { ...DEFAULT_CONFIG, enabledSites: state.sites.map((s) => s.id) };
  }
  if (authR.status === 'fulfilled') state.auth = authR.value.sites || {};
  if (favR.status === 'fulfilled') setFavorites(favR.value.items || []);
  if (pingR.status === 'fulfilled') {
    state.mode = pingR.value.mode || 'mock';
    state.version = pingR.value.version || '0.1.0';
  }
  applyTheme();
  // v1.2 性能：历史配置里 imageQuality=preview 的用户默认迁移到缩略图（可再次手动切回）
  try {
    if (!store.get('qualityMigratedV12', false)) {
      store.set('qualityMigratedV12', true);
      if ((state.config.imageQuality || 'preview') === 'preview') {
        state.config = { ...state.config, imageQuality: 'thumb' };
        setTimeout(() => { persistConfig().catch(() => {}); }, 800);
      }
    }
  } catch { /* 忽略 */ }
  lastAuthRefresh = Date.now();
  state.ready = true;
  emit('ready');
  return state;
}

/* ── 站点 ─────────────────────────────────────────────────── */
export const site = (id) => state.siteMap[id] || { id, name: id, color: '#64748b', caps: [], loginModes: [] };
export const siteStyle = (id) => `--sc:${site(id).color}`;
export const hasCap = (siteId, cap) => site(siteId).caps?.includes(cap);
export const enabledSites = () => state.sites.filter((s) => state.config?.enabledSites?.includes(s.id));
export const siteName = (id) => site(id).name;

/* ── 配置 ─────────────────────────────────────────────────── */
export function updateConfig(patch, { save = true, event = 'config' } = {}) {
  state.config = { ...state.config, ...patch };
  applyTheme();
  emit(event, state.config);
  if (save) queueSave();
  return state.config;
}

function queueSave() {
  if (saveTimer) clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    saveTimer = null;
    persistConfig();
  }, 450);
}

export async function persistConfig() {
  if (saving) { queueSave(); return; }
  saving = true;
  try {
    // auth 只能经 /api/auth/* 修改：自动保存必须剥离 auth，
    // 否则会把启动时缓存的旧登录态写回，覆盖刚完成的网页验证 / 登录
    const { auth: _auth, ...payload } = state.config || {};
    await api.putConfig(payload);
    lastSavedAt = Date.now();
    emit('config-saved');
  } catch (e) {
    emit('config-error', e);
    throw e;
  } finally {
    saving = false;
  }
}

/** 从后端重新拉取并合并 config（含 auth），用于原生 webLogin / 登录成功之后 */
export async function refreshConfig() {
  const resp = await api.getConfig();
  if (!resp?.config) return state.config;
  const merged = { ...state.config, ...resp.config };
  if (!merged.enabledSites?.length) merged.enabledSites = state.sites.map((x) => x.id);
  state.config = merged;
  applyTheme();
  emit('config', state.config);
  return state.config;
}

/** 刷新 authStatus（登录角标的唯一来源） */
export async function refreshAuthStatus({ silent = true } = {}) {
  try {
    const resp = await api.authStatus();
    if (resp?.sites) {
      setAuthStatus(resp.sites);
      lastAuthRefresh = Date.now();
    }
    return state.auth;
  } catch (e) {
    if (!silent) throw e;
    return state.auth;
  }
}

export function markAuthFresh() { lastAuthRefresh = Date.now(); }
export const sinceAuthRefresh = () => Date.now() - lastAuthRefresh;

/** 切回前台 / 切页时调用：距上次刷新 >10s 才静默刷新 auth 与 config（并发去重） */
export async function maybeRefreshSession(maxAge = 10000) {
  if (Date.now() - lastAuthRefresh < maxAge) return false;
  if (sessionRefreshPromise) return sessionRefreshPromise;
  sessionRefreshPromise = (async () => {
    try {
      await refreshAuthStatus();
      await refreshConfig();
      return true;
    } catch { return false; }
    finally { sessionRefreshPromise = null; }
  })();
  return sessionRefreshPromise;
}

export function applyTheme() {
  const cfg = state.config || DEFAULT_CONFIG;
  const root = document.documentElement;
  let theme = cfg.theme || 'dark';
  if (theme === 'auto') {
    try { theme = matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'; } catch { theme = 'dark'; }
  }
  root.dataset.theme = theme;
  const accent = /^#[0-9a-f]{6}$/i.test(cfg.accent || '') ? cfg.accent : '#22d3ee';
  root.style.setProperty('--accent', accent);
  root.style.setProperty('--accent-soft', hexA(accent, 0.26));
  root.style.setProperty('--accent-line', hexA(accent, 0.45));
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute('content', theme === 'light' ? '#f5f2fb' : '#07050f');
}

/* ── 站点开关 ─────────────────────────────────────────────── */
export function setSiteEnabled(id, enabled) {
  const set = new Set(state.config.enabledSites || []);
  if (enabled) set.add(id); else set.delete(id);
  updateConfig({ enabledSites: [...set] });
}

/* ── 收藏 ─────────────────────────────────────────────────── */
const keyOf = (it) => `${it.site}:${it.id}`;
export const favKey = (s, id) => `${s}:${id}`;
export const isFav = (s, id) => state.favKeys.has(favKey(s, id));

export function setFavorites(items) {
  state.favorites = items || [];
  state.favKeys = new Set(state.favorites.map(keyOf));
  emit('favorites', state.favorites);
}

export async function toggleFavorite(item) {
  if (!item) return false;
  const key = keyOf(item);
  const willAdd = !state.favKeys.has(key);
  // 乐观更新
  if (willAdd) {
    state.favorites = [item, ...state.favorites.filter((f) => keyOf(f) !== key)];
    state.favKeys.add(key);
  } else {
    state.favorites = state.favorites.filter((f) => keyOf(f) !== key);
    state.favKeys.delete(key);
  }
  emit('favorites', state.favorites);
  try {
    if (willAdd) await api.addFavorite(item);
    else await api.removeFavorite({ site: item.site, id: item.id });
    return willAdd;
  } catch (e) {
    // 回滚
    if (willAdd) {
      state.favKeys.delete(key);
      state.favorites = state.favorites.filter((f) => keyOf(f) !== key);
    } else {
      state.favKeys.add(key);
      state.favorites = [item, ...state.favorites];
    }
    emit('favorites', state.favorites);
    throw e;
  }
}

/* ── 账号 ─────────────────────────────────────────────────── */
export function setAuthStatus(sites) {
  state.auth = sites || {};
  emit('auth', state.auth);
}
export function authOf(siteId) {
  return state.auth?.[siteId] || { loggedIn: false };
}
export const loggedInSites = () => state.sites.filter((s) => authOf(s.id).loggedIn);

/* ── AI 厂商 ──────────────────────────────────────────────── */
export const aiProviders = () => state.config?.aiProviders || [];
export const activeProvider = () => {
  const list = aiProviders();
  return list.find((p) => p.id === state.config?.activeProviderId) || list[0];
};
export const configuredProviders = () => aiProviders().filter((p) => p.apiKey);
export function upsertProvider(p) {
  const list = [...aiProviders()];
  const i = list.findIndex((x) => x.id === p.id);
  if (i >= 0) list[i] = { ...list[i], ...p }; else list.push(p);
  const patch = { aiProviders: list };
  if (!state.config.activeProviderId) patch.activeProviderId = p.id;
  updateConfig(patch);
}
export function removeProvider(id) {
  const list = aiProviders().filter((p) => p.id !== id);
  const patch = { aiProviders: list };
  if (state.config.activeProviderId === id) patch.activeProviderId = list[0]?.id;
  updateConfig(patch);
}

/* ── 图片质量 ─────────────────────────────────────────────── */
export function effectiveImageQuality() {
  const q = state.config?.imageQuality;
  return q === 'thumb' || q === 'preview' || q === 'full' ? q : 'thumb';
}

/** 瀑布流卡片图：默认缩略图（性能），设置里可切预览/原图 */
export function cardImage(item) {
  if (!item) return '';
  const q = effectiveImageQuality();
  const u = (q === 'thumb' && item.thumbnail)
    || (q === 'preview' && item.preview)
    || (q === 'full' && (item.preview || item.full))
    || item.thumbnail || item.preview;
  return imgUrl(u || '');
}

/* ── NSFW 判定 ────────────────────────────────────────────── */
export const isNsfwRating = (rating) => rating === 'explicit' || rating === 'questionable';
export function shouldBlur(rating) {
  return !!(state.config?.blurNsfw && isNsfwRating(rating));
}
export function isBlacklisted(item) {
  const bl = state.config?.blacklistTags || [];
  if (!bl.length || !item?.tags?.length) return false;
  const set = new Set(bl.map((t) => t.toLowerCase()));
  return item.tags.some((t) => set.has(String(t).toLowerCase()));
}

/* ── 本地杂项 ─────────────────────────────────────────────── */
export const RECENT_SEARCH_KEY = 'recent-searches';
export function pushRecentSearch(q) {
  if (!q || q.length < 1) return;
  const list = (store.get(RECENT_SEARCH_KEY, []) || []).filter((x) => x !== q);
  list.unshift(q);
  store.set(RECENT_SEARCH_KEY, list.slice(0, 10));
}
export const recentSearches = () => store.get(RECENT_SEARCH_KEY, []) || [];
export function clearRecentSearches() { store.set(RECENT_SEARCH_KEY, []); }

export const readerPrefs = (key) => store.get('reader.' + key, null);
export const setReaderPrefs = (key, v) => store.set('reader.' + key, v);

export const clampFont = (v) => clamp(Number(v) || 1, 0.85, 1.6);
