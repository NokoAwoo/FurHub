// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* router.js — history.pushState 路由（APK 物理返回键 ← WebView.goBack → popstate） */
import { $, esc } from './util.js';

const VIEWS = {};
let mounted = null;          // { name, params, el, cleanupFns:Set, key }
let navSeq = 0;
let viewEl = null;
let hooks = { onRoute: () => {}, onBeforeRoute: null };
let helpers = {};
const scrollMap = new Map();
let transitioning = false;

export const TAB_OF = {
  discover: 'discover', search: 'search', following: 'following', novels: 'novels', novel: 'novels',
  me: 'me', settings: 'me', post: 'discover', artist: 'discover',
};

export function initRouter({ views, viewElement, onRoute, onBeforeRoute, helpers: hl }) {
  Object.assign(VIEWS, views);
  viewEl = viewElement;
  hooks.onRoute = onRoute || (() => {});
  hooks.onBeforeRoute = onBeforeRoute || null;
  helpers = hl || {};
  if ('scrollRestoration' in history) history.scrollRestoration = 'manual';
  // 初始 entry 打标，depth=0
  const initial = parseLocation();
  const state = history.state;
  if (!state || !state.furhub) {
    history.replaceState({ furhub: true, name: initial.name, params: initial.params, furhubDepth: 0 }, '', buildUrl(initial.name, initial.params));
  }
  window.addEventListener('popstate', () => render(parseLocation(), { pop: true }));
  document.addEventListener('click', onDocumentClick);
  render(parseLocation(), { initial: true });
}

/* ── URL 构造 / 解析 ─────────────────────────────────────────── */
export function buildUrl(name, params = {}) {
  const q = new URLSearchParams();
  q.set('p', name);
  for (const [k, v] of Object.entries(params || {})) {
    if (v === undefined || v === null || v === '') continue;
    q.set(k, String(v));
  }
  return `/?${q.toString()}`;
}

export function parseLocation() {
  const q = new URLSearchParams(location.search);
  const name = q.get('p') || 'discover';
  const params = {};
  for (const [k, v] of q.entries()) if (k !== 'p') params[k] = v;
  return { name: VIEWS[name] ? name : 'discover', params };
}

export const current = () => ({ name: mounted?.name || 'discover', params: mounted?.params || {} });
export const depth = () => history.state?.furhubDepth ?? 0;

/* ── 导航 ───────────────────────────────────────────────────── */
export function go(name, params = {}, { replace = false } = {}) {
  if (!VIEWS[name]) name = 'discover';
  saveScroll();
  const url = buildUrl(name, params);
  if (replace) {
    history.replaceState({ furhub: true, name, params, furhubDepth: depth() }, '', url);
  } else {
    history.pushState({ furhub: true, name, params, furhubDepth: depth() + 1 }, '', url);
  }
  render({ name, params });
}

export function back() {
  if (depth() > 0) history.back();
  else go('discover', {}, { replace: true });
}

/** 生成链接属性，供 document 级点击委托使用 */
export function navAttr(name, params = {}) {
  return `href="${esc(buildUrl(name, params))}" data-nav="${esc(name)}" data-params="${esc(encodeURIComponent(JSON.stringify(params)))}"`;
}

function onDocumentClick(e) {
  const a = e.target.closest('[data-nav]');
  if (!a) return;
  e.preventDefault();
  let params = {};
  try { params = JSON.parse(decodeURIComponent(a.dataset.params || '%7B%7D')); } catch { /* noop */ }
  go(a.dataset.nav, params);
}

/* ── 渲染 ───────────────────────────────────────────────────── */
function saveScroll() {
  if (!mounted || !viewEl) return;
  scrollMap.set(mounted.key, viewEl.scrollTop);
}

function scrollKey(name, params) { return name + ':' + JSON.stringify(params || {}); }

function cleanupMounted() {
  if (!mounted) return;
  try { mounted.cleanupFns.forEach((fn) => { try { fn(); } catch (e) { console.error('[router] cleanup', e); } }); } catch { /* noop */ }
  mounted = null;
}

function render(route, { pop = false, initial = false } = {}) {
  const def = VIEWS[route.name] || VIEWS.discover;
  if (!def) return;
  const token = ++navSeq;
  const cleanupFns = new Set();
  const key = scrollKey(route.name, route.params);

  const ctx = {
    name: route.name,
    params: route.params,
    container: viewEl,
    isPop: pop,
    isInitial: initial,
    topbar: (opts) => helpers.topbar?.(opts),
    setMode: (m) => helpers.setMode?.(m),
    setTabbar: (v) => helpers.setTabbar?.(v),
    openDrawer: () => helpers.openDrawer?.(),
    onCleanup(fn) { cleanupFns.add(fn); return () => cleanupFns.delete(fn); },
    onNextCleanup(fn) { cleanupFns.add(fn); return () => cleanupFns.delete(fn); },
  };
  try { hooks.onBeforeRoute?.({ name: route.name, params: route.params, def }); } catch (e) { console.error('[router] beforeRoute', e); }

  let el;
  try {
    el = def.render(ctx);
  } catch (e) {
    console.error('[router] view render error', e);
    el = document.createElement('div');
    el.className = 'page';
    el.innerHTML = `<div class="state-block"><div class="state-title">页面渲染失败</div><div class="state-desc">${esc(e?.message || '未知错误')}</div></div>`;
  }
  if (token !== navSeq) { cleanupFns.forEach((f) => f?.()); return; }

  const prevScrollKey = mounted?.key;
  if (mounted && viewEl) scrollMap.set(prevScrollKey, viewEl.scrollTop);
  cleanupMounted();
  mounted = { name: route.name, params: route.params, el, cleanupFns, key };

  const doSwap = () => {
    if (token !== navSeq) return;
    viewEl.scrollTop = 0;
    viewEl.replaceChildren(el);
    // 恢复滚动位置（仅历史前进/后退）：列表可能先渲染骨架/缓存，内容高度未就绪时重试
    const saved = scrollMap.get(key);
    if (pop && saved) restoreScroll(saved);
    hooks.onRoute({ name: route.name, params: route.params, def, ctx, el });
    if (typeof def.afterMount === 'function') {
      try { def.afterMount({ ctx, el }); } catch (e) { console.error('[router] afterMount', e); }
    }
  };

  // View Transitions API（不支持时回退到 CSS 动画）
  if (typeof document.startViewTransition === 'function' && !pop && !initial && !transitioning) {
    try {
      transitioning = true;
      const vt = document.startViewTransition(doSwap);
      vt.finished.finally(() => { transitioning = false; });
    } catch {
      transitioning = false;
      doSwap();
    }
  } else {
    doSwap();
  }
}

/** 恢复滚动位置：内容异步渲染时最多重试 ~1.2s，直到能滚到目标位置 */
function restoreScroll(target) {
  if (!target || !viewEl) return;
  let tries = 0;
  const attempt = () => {
    if (!viewEl || !mounted) return;
    viewEl.scrollTop = target;
    const reached = Math.abs(viewEl.scrollTop - target) < 6;
    const canScrollMore = viewEl.scrollHeight - viewEl.clientHeight > viewEl.scrollTop + 6;
    if (!reached && canScrollMore && tries++ < 30) setTimeout(attempt, 40);
  };
  requestAnimationFrame(attempt);
  setTimeout(attempt, 120);
  setTimeout(attempt, 400);
}

/** 供视图在自身数据加载后刷新 topbar/URL（replace 不新增历史） */
export function replaceParams(partial, { notify = true } = {}) {
  if (!mounted) return;
  const params = { ...mounted.params, ...partial };
  for (const k of Object.keys(params)) if (params[k] === undefined || params[k] === null || params[k] === '') delete params[k];
  if (JSON.stringify(params) === JSON.stringify(mounted.params)) return;
  mounted.params = params;
  history.replaceState({ ...(history.state || {}), furhub: true, name: mounted.name, params }, '', buildUrl(mounted.name, params));
  if (notify) hooks.onRoute({ name: mounted.name, params, def: VIEWS[mounted.name], ctx: null, el: mounted.el, silent: true });
}

/** 重新执行当前视图（数据刷新） */
export function reload() {
  if (!mounted) return;
  const route = { name: mounted.name, params: mounted.params };
  cleanupMounted();
  render(route);
}
