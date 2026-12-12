// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* app.js — 启动引导 / 视图注册 / 全局错误与调试 */
import { $, bindRipple, esc } from './util.js';
import { bootstrap, state, maybeRefreshSession, persistConfig, markAuthFresh } from './store.js';
import { initShell, setRoute, setTopbar, setMode, setTabbarVisible, resetTopbar, openDrawer } from './shell.js';
import { go, back, initRouter, navAttr } from './router.js';
import { bootScreen, toast } from './ui.js';
import { initLazyImages, observeImages, siteBadge } from './cards.js';
import { api } from './api.js';
import { icon } from './icons.js';
import { handleWebLoginDone, native } from './bridge.js';

import { view as discover } from './views/discover.js';
import { view as search } from './views/search.js';
import { view as post } from './views/post.js';
import { view as artist } from './views/artist.js';
import { view as following } from './views/following.js';
import { view as novels } from './views/novels.js';
import { view as novel } from './views/reader.js';
import { view as me } from './views/me.js';
import { view as settings } from './views/settings.js';

const VIEWS = {
  discover, search, post, artist, following, novels, novel, me, settings,
  debug: makeDebugView(),
};

/* ═══════════════ 滚动性能：rAF 合并 + 滚动态降级 ═══════════════ */
function setupScrollPerf() {
  const view = document.getElementById('view');
  if (!view) return;
  let raf = 0;
  let idle = 0;
  view.addEventListener('scroll', () => {
    if (raf) return;
    raf = requestAnimationFrame(() => {
      raf = 0;
      document.body.classList.add('is-scrolling');
      clearTimeout(idle);
      idle = setTimeout(() => document.body.classList.remove('is-scrolling'), 140);
    });
  }, { passive: true });
}

/* ═══════════════ 原生桥回调（APK WebView 注入） ═══════════════ */
window.__furHubWebLogin = (jsonString) => {
  handleWebLoginDone(jsonString).catch((e) => console.warn('[bridge] webLogin callback failed', e));
};
window.__fhVibrate = (ms) => native.vibrate(ms);

/* ═══════════════ 调试模式（?debug=1 显示 JS 错误计数） ═══════════════ */
const DEBUG = new URLSearchParams(location.search).get('debug') === '1';
const errors = [];
window.__furhubErrors = errors;

function recordError(type, payload) {
  errors.push({ type, payload: String(payload?.stack || payload?.message || payload), time: Date.now() });
  renderDebugBadge();
}
window.addEventListener('error', (e) => recordError('error', e.error || e.message));
window.addEventListener('unhandledrejection', (e) => recordError('unhandledrejection', e.reason));
if (DEBUG) {
  const origError = console.error.bind(console);
  console.error = (...args) => { recordError('console.error', args.join(' ')); origError(...args); };
}

let debugBadge = null;
function renderDebugBadge() {
  if (!DEBUG) return;
  if (!debugBadge) {
    debugBadge = document.createElement('button');
    debugBadge.style.cssText = 'position:fixed;left:8px;bottom:calc(env(safe-area-inset-bottom) + 84px);z-index:999;padding:6px 10px;border-radius:999px;font:600 11px/1.4 system-ui;background:#111;color:#0f0;border:1px solid #0f0;box-shadow:0 4px 20px #000a';
    debugBadge.addEventListener('click', () => {
      const list = errors.slice(-8).map((e, i) => `${i + 1}. [${e.type}] ${e.payload.slice(0, 180)}`).join('\n\n');
      alert(errors.length ? list : '没有捕获到 JS 错误');
    });
    document.body.appendChild(debugBadge);
  }
  debugBadge.textContent = `JS 错误: ${errors.length}`;
  debugBadge.style.color = errors.length ? '#f66' : '#6f6';
  debugBadge.style.borderColor = errors.length ? '#f66' : '#6f6';
}

/* ═══════════════ 全局 toast 桥接 ═══════════════ */
window.addEventListener('furhub-toast', (e) => toast(e.detail?.message, e.detail));

/* ═══════════════ 启动 ═══════════════ */
async function main() {
  initLazyImages();
  bindRipple(document);
  setupScrollPerf();
  const boot = bootScreen();
  try {
    await bootstrap();
  } catch (e) {
    console.error('[app] bootstrap failed', e);
    boot.fail(e?.message || '本地服务未启动');
    return;
  }

  initShell({ go, back });
  initRouter({
    views: VIEWS,
    viewElement: $('#view'),
    onBeforeRoute: () => { resetTopbar(); setMode('default'); setTabbarVisible(true); },
    onRoute: ({ name, params, def }) => {
      setRoute({ name, params });
      // 切页时静默校对登录态 / 配置（内部 10s 节流）
      maybeRefreshSession().catch(() => {});
      // 兜底顶栏 / 模式（视图在 render 中已设置，这里只处理未设置的）
      const meta = def.meta || {};
      if (meta.mode) setMode(meta.mode);
      observeImages($('#view'));
    },
    helpers: {
      topbar: setTopbar,
      setMode,
      setTabbar: setTabbarVisible,
      openDrawer,
    },
  });
  // 等首屏视图完成第一次绘制（两帧）+ 少量缓冲，再做淡出过渡，避免硬切
  requestAnimationFrame(() => requestAnimationFrame(() => {
    setTimeout(() => boot.done(), 260);
  }));

  if (DEBUG) {
    renderDebugBadge();
    console.info('[FurHub] debug 模式启用，JS 错误数会显示在左下角');
  }
  // 页面隐藏时持久化配置；切回前台时静默刷新登录态（10s 节流）
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') {
      persistConfig().catch(() => {});
    } else {
      maybeRefreshSession().catch(() => {});
    }
  });
  // 全局点击：data-action=retry 等由各视图自行处理；这里只兜底顶部/底部
  document.addEventListener('click', (e) => {
    const nav = e.target.closest('[data-nav]');
    if (nav) observeImages($('#view'));
  });
}

/* ═══════════════ 调试 / 自检视图 ═══════════════ */
function makeDebugView() {
  const view = {
    name: 'debug',
    render(ctx) {
      ctx.topbar({ title: '调试自检', sub: 'API 连通性与契约检查', back: true, backFn: () => go('discover') });
      const el = document.createElement('div');
      el.className = 'page page-pad';
      const checks = [
        ['GET /api/ping', () => api.ping()],
        ['GET /api/sites', () => api.sites()],
        ['GET /api/config', () => api.getConfig()],
        ['GET /api/feed?site=all&mode=hot', () => api.feed({ site: 'all', mode: 'hot', period: 'week', limit: 6 })],
        ['GET /api/search?q=fox', () => api.search({ q: 'fox', sites: 'e621,furaffinity', limit: 6 })],
        ['GET /api/post?site=e621&id=1001', () => api.post({ site: 'e621', id: '1001' })],
        ['GET /api/artist?site=furaffinity', () => api.artist({ site: 'furaffinity', name: 'AuroraFox' })],
        ['GET /api/novels?site=all', () => api.novels({ site: 'all' })],
        ['GET /api/novel?site=furaffinity&id=fa-novel-1', () => api.novel({ site: 'furaffinity', id: 'fa-novel-1' })],
        ['GET /api/tags?q=fo', () => api.tags({ q: 'fo' })],
        ['GET /api/following?site=all', () => api.following({ site: 'all' })],
        ['GET /api/auth/status', () => api.authStatus()],
        ['GET /api/favorites', () => api.favorites()],
        ['GET /api/history', () => api.history()],
        ['GET /api/translate/providers', () => api.providers()],
        ['POST /api/translate', () => api.translate({ texts: ['The rain had stopped an hour ago.'] })],
      ];
      el.innerHTML = `<div class="view-head"><h1>调试自检</h1><div class="sub">逐项检查 mock / dev server 契约；同时捕获页面 JS 错误。</div></div>
        <div class="glass glass-panel stack gap-8" id="debug-list">
          ${checks.map(([name], i) => `<div class="row-between" data-check="${i}"><span class="small mono">${esc(name)}</span><span class="tiny faint" data-res>等待…</span></div>`).join('<div class="divider"></div>')}
        </div>
        <div class="glass glass-panel stack gap-8 mt-16">
          <div class="panel-title">${icon('alert-circle', 17)}JS 错误</div>
          <div class="tiny faint" id="debug-errors">数量：0</div>
          <div class="tiny mono faint" id="debug-error-list" style="white-space:pre-wrap"></div>
        </div>
        <div class="row gap-12 mt-16">
          <button class="btn btn-glass grow" data-action="goto-discover">${icon('compass', 17)}回到发现</button>
          <button class="btn btn-glass grow" data-action="open-settings">${icon('settings', 17)}设置</button>
        </div>`;
      (async () => {
        let pass = 0;
        for (let i = 0; i < checks.length; i++) {
          const resEl = el.querySelector(`[data-check="${i}"] [data-res]`);
          const t0 = performance.now();
          try {
            await checks[i][1]();
            const ms = Math.round(performance.now() - t0);
            resEl.textContent = `PASS · ${ms}ms`;
            resEl.style.color = 'var(--green)';
            pass++;
          } catch (e) {
            resEl.textContent = `FAIL · ${e.message?.slice(0, 40) || 'error'}`;
            resEl.style.color = 'var(--red)';
          }
          const errEl = el.querySelector('#debug-errors');
          if (errEl) errEl.textContent = `数量：${errors.length} · API：${pass}/${checks.length} 通过`;
        }
        const listEl = el.querySelector('#debug-error-list');
        if (listEl) listEl.textContent = errors.slice(-6).map((e) => `[${e.type}] ${e.payload.slice(0, 120)}`).join('\n') || '无';
      })();
      el.querySelector('[data-action="goto-discover"]').addEventListener('click', () => go('discover'));
      el.querySelector('[data-action="open-settings"]').addEventListener('click', () => go('settings'));
      return el;
    },
  };
  return view;
}

main().catch((e) => {
  console.error('[app] fatal', e);
  const boot = document.getElementById('boot-screen');
  if (boot) boot.remove();
  document.body.insertAdjacentHTML('beforeend', `<div class="state-block" style="padding-top:120px">
    <div class="state-title">应用启动失败</div>
    <div class="state-desc">${esc(e?.message || '未知错误')}</div>
    <button class="btn btn-primary mt-16" onclick="location.reload()">重新加载</button>
  </div>`);
});
