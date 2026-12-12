// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* shell.js — 应用外壳：渐变顶栏 / 玻璃底栏 / 侧边抽屉 / 沉浸模式 */
import { icon } from './icons.js';
import { $, esc, vibrate } from './util.js';
import { state, site, enabledSites, authOf, siteStyle, on as onStore, loggedInSites } from './store.js';
import { TAB_OF } from './router.js';

const TABS = [
  { id: 'discover', label: '发现', icon: 'compass' },
  { id: 'search', label: '搜索', icon: 'search' },
  { id: 'following', label: '关注', icon: 'users' },
  { id: 'novels', label: '小说', icon: 'book-open' },
  { id: 'me', label: '我的', icon: 'user' },
];

const DRAWER_NAV = [
  { id: 'discover', label: '发现流', icon: 'compass' },
  { id: 'search', label: '聚合搜索', icon: 'search' },
  { id: 'following', label: '关注流', icon: 'users' },
  { id: 'novels', label: '小说阅读', icon: 'book-open' },
  { id: 'favorites', label: '我的收藏', icon: 'heart' },
  { id: 'history', label: '浏览历史', icon: 'history' },
  { id: 'settings', label: '设置', icon: 'settings' },
];

let viewEl, topbarEl, tabbarEl, drawerRoot;
let goFn = () => {};
let backFn = () => {};
let currentRoute = { name: 'discover', params: {} };
let topbarState = null;
let mode = 'default';
let scrolled = false;
let drawerOpen = false;
let tabbarHidden = false;
let pill = null;
let drawerNodes = null;

export function initShell({ go, back }) {
  goFn = go; backFn = back;
  viewEl = $('#view');
  topbarEl = $('#topbar');
  tabbarEl = $('#tabbar');
  drawerRoot = $('#drawer-root');

  buildTabbar();
  buildDrawer();
  bindGlobal();
  renderTopbar();

  onStore('config', () => { renderTopbar(); renderDrawer(); });
  onStore('auth', () => renderDrawer());
  onStore('ready', () => renderDrawer());

  viewEl.addEventListener('scroll', onScroll, { passive: true });
  window.addEventListener('resize', () => requestAnimationFrame(positionPill), { passive: true });
}

/* ═══════════════ 顶栏 ═══════════════ */
export function setTopbar(opts = {}) {
  const prev = topbarState;
  topbarState = { variant: 'page', title: '', sub: '', back: false, actions: [], transparent: false, hide: false, ...opts };
  if (prev && JSON.stringify({ t: prev.title, s: prev.sub, v: prev.variant, h: prev.hide, a: prev.actions?.map((x) => x.icon) }) ===
    JSON.stringify({ t: topbarState.title, s: topbarState.sub, v: topbarState.variant, h: topbarState.hide, a: topbarState.actions?.map((x) => x.icon) })) {
    // 只更新状态，不重建（保留滚动玻璃态判断）
    return;
  }
  renderTopbar();
}

export function resetTopbar() {
  topbarState = null;
}

function renderTopbar() {
  if (!topbarEl) return;
  const o = topbarState || { variant: 'page', title: '', sub: '', actions: [], back: false };
  const isBrand = o.variant === 'brand';
  const items = [];
  if (isBrand) {
    items.push(`<button class="tb-btn" data-shell="menu" aria-label="打开侧边栏">${icon('menu', 23)}</button>`);
    items.push(`<div class="tb-brand">
      <div class="tb-logo"><img class="brand-icon" src="img/app-icon.png" alt="" onerror="this.remove()"><span class="brand-fb">F</span></div>
      <div class="tb-brand-text">
        <span class="tb-name grad-text">FurHub</span>
        <span class="tb-tag"><i></i>${esc(state.mode === 'mock' ? 'MOCK 模式' : '本地服务')}</span>
      </div>
    </div>`);
  } else if (o.back) {
    items.push(`<button class="tb-btn" data-shell="back" aria-label="返回">${icon('back', 23)}</button>`);
  } else {
    items.push(`<button class="tb-btn" data-shell="menu" aria-label="打开侧边栏">${icon('menu', 23)}</button>`);
  }
  if (!isBrand) {
    items.push(`<div class="tb-title-block grow">
      <span class="tb-title ellipsis">${esc(o.title || '')}</span>
      ${o.sub ? `<span class="tb-sub ellipsis">${esc(o.sub)}</span>` : ''}
    </div>`);
  } else {
    items.push('<div class="grow"></div>');
  }
  const actions = (o.actions || []).filter(Boolean).map((a) => {
    return `<button class="tb-btn" data-topbar-action="${esc(a.id || a.icon)}" aria-label="${esc(a.label || '操作')}" ${a.badge ? `style="position:relative"` : ''}>
      ${icon(a.icon, a.size || 21)}${a.badge ? '<span class="dot-badge"></span>' : ''}
    </button>`;
  }).join('');
  items.push(`<div class="tb-actions">${actions}</div>`);

  topbarEl.innerHTML = items.join('');
  topbarEl.classList.toggle('is-floating', !!o.transparent || mode === 'detail');
  topbarEl.classList.toggle('is-glass', !(o.transparent || mode === 'detail') || scrolled);
  topbarEl.classList.toggle('is-hidden', mode === 'reader' || !!o.hide);

  // 动作绑定
  for (const a of o.actions || []) {
    if (!a) continue;
    const btn = topbarEl.querySelector(`[data-topbar-action="${CSS.escape(a.id || a.icon)}"]`);
    btn?.addEventListener('click', () => { vibrate(6); a.onTap?.(); });
  }
  topbarEl.querySelector('[data-shell="menu"]')?.addEventListener('click', openDrawer);
  topbarEl.querySelector('[data-shell="back"]')?.addEventListener('click', () => { vibrate(6); (topbarState?.backFn || backFn)(); });
}

export function setTopbarScrolled(v) {
  scrolled = v;
  if (!topbarEl) return;
  const floating = topbarState?.transparent || mode === 'detail';
  if (floating) topbarEl.classList.toggle('is-glass', v);
}

/* ═══════════════ 底栏 ═══════════════ */
function buildTabbar() {
  tabbarEl.innerHTML = `<span class="tab-pill" id="tab-pill"></span>` + TABS.map((t) => `
    <button class="tab" data-tab="${t.id}" aria-label="${esc(t.label)}">
      ${icon(t.icon, 22)}
      <span class="tab-label">${esc(t.label)}</span>
    </button>`).join('');
  pill = $('#tab-pill', tabbarEl);
  tabbarEl.querySelectorAll('[data-tab]').forEach((btn) => {
    btn.addEventListener('click', () => {
      vibrate(6);
      const tab = btn.dataset.tab;
      if (currentRoute.name === tab) {
        // 重复点击：回到顶部
        viewEl.scrollTo({ top: 0, behavior: 'smooth' });
        return;
      }
      goFn(tab, {});
    });
  });
}

function positionPill() {
  if (!pill) return;
  const active = tabbarEl.querySelector('.tab.active');
  const index = active ? TABS.findIndex((t) => t.id === active.dataset.tab) : 0;
  if (index < 0) return;
  const w = tabbarEl.clientWidth / TABS.length;
  pill.style.width = w + 'px';
  pill.style.transform = `translate3d(${index * w}px,0,0)`;
}

export function setActiveTab(name) {
  const tabId = TAB_OF[name] || 'discover';
  tabbarEl?.querySelectorAll('[data-tab]').forEach((b) => {
    const on = b.dataset.tab === tabId;
    b.classList.toggle('active', on);
    b.setAttribute('aria-current', on ? 'page' : 'false');
  });
  positionPill();
}

export function setTabbarVisible(v) {
  tabbarHidden = !v;
  tabbarEl?.classList.toggle('is-hidden', tabbarHidden || mode === 'reader');
}

/* ═══════════════ 模式 ═══════════════ */
export function setMode(next = 'default') {
  mode = next;
  if (!viewEl) return;
  viewEl.className = 'view' + (next === 'detail' ? ' immersive' : '') + (next === 'reader' ? ' is-reader' : '');
  topbarEl?.classList.toggle('is-hidden', next === 'reader');
  tabbarEl?.classList.toggle('is-hidden', next === 'reader' || next === 'detail' || tabbarHidden);
  if (next !== 'detail') setTopbarScrolled(false);
  renderTopbar();
}

export const getMode = () => mode;

let scrollRaf = 0;
function onScroll() {
  if (scrollRaf) return;
  scrollRaf = requestAnimationFrame(() => {
    scrollRaf = 0;
    if (mode === 'detail') setTopbarScrolled(viewEl.scrollTop > 80);
  });
}

/* ═══════════════ 路由联动 ═══════════════ */
export function setRoute(route) {
  currentRoute = route;
  setActiveTab(route.name);
  updateDrawerActive();
  if (mode !== 'default') return;
  // 默认顶栏（视图会在 render 中覆盖）
  if (!topbarState) renderTopbar();
}

/* ═══════════════ 抽屉 ═══════════════ */
function buildDrawer() {
  drawerRoot.innerHTML = `<div class="scrim" id="scrim"></div>
    <aside class="drawer" id="drawer" aria-label="侧边栏" aria-hidden="true"></aside>`;
  renderDrawer();
}

function renderDrawer() {
  const drawer = $('#drawer');
  if (!drawer) return;
  const enabled = enabledSites();
  const loginSites = state.sites.filter((s) => s.loginModes?.length);
  const cnt = state.favorites.length;
  const activeSite = currentRoute.name === 'discover' ? currentRoute.params.site || 'all' : null;
  drawer.innerHTML = `
    <div class="drawer-head">
      <div class="tb-logo"><img class="brand-icon" src="img/app-icon.png" alt="" onerror="this.remove()"><span class="brand-fb">F</span></div>
      <div>
        <div class="drawer-title grad-text">FurHub</div>
        <div class="drawer-motto">${state.sites.length} 个站点 · 一个画廊</div>
      </div>
      <button class="tb-btn drawer-close" data-shell="close-drawer" aria-label="关闭侧边栏">${icon('close', 21)}</button>
    </div>

    <div class="drawer-group">
      <div class="drawer-group-title">站点速览</div>
      <div class="site-quick">
        <button class="site-quick-chip ${activeSite === 'all' ? 'active' : ''}" data-site-quick="all">
          ${icon('layers', 15)} 全部
        </button>
        ${enabled.map((s) => `<button class="site-quick-chip ${activeSite === s.id ? 'active' : ''}" style="--sc:${s.color}" data-site-quick="${esc(s.id)}">
          <span class="site-dot"></span>${esc(s.name)}
        </button>`).join('')}
      </div>
    </div>

    <div class="drawer-group">
      <div class="drawer-group-title">导航</div>
      <div class="drawer-nav">
        ${DRAWER_NAV.map((n) => {
          const isMeTab = n.id === 'favorites' || n.id === 'history';
          const routeName = isMeTab ? 'me' : n.id;
          const active = currentRoute.name === routeName && (!isMeTab || (currentRoute.params.tab || 'favorites') === n.id) ||
            (routeName === 'me' && currentRoute.name === 'me' && !isMeTab && !(currentRoute.params.tab === 'favorites' || currentRoute.params.tab === 'history'));
          return `<button class="drawer-item ${active ? 'active' : ''}" data-drawer-nav="${n.id}">
            ${icon(n.icon, 21)}<span class="grow">${esc(n.label)}</span>
            ${n.id === 'favorites' ? `<span class="pill">${cnt}</span>` : ''}
          </button>`;
        }).join('')}
      </div>
    </div>

    <div class="drawer-group">
      <div class="drawer-group-title">账号状态</div>
      <div class="account-strip">
        ${loginSites.map((s) => {
          const a = authOf(s.id);
          return `<button class="account-row" data-drawer-account="${esc(s.id)}">
            <span class="status ${a.loggedIn ? 'on' : 'off'}"></span>
            <span class="account-name">${esc(s.name)}</span>
            <span class="account-user">${a.loggedIn ? esc(a.displayName || '已登录') : '未登录'}</span>
          </button>`;
        }).join('')}
      </div>
    </div>

    <div class="drawer-foot">
      <button class="btn btn-glass btn-block" data-drawer-nav="settings">${icon('settings', 17)}设置与账号</button>
      <div class="drawer-version">
        <span class="mode-tag">${state.mode === 'mock' ? 'MOCK' : 'LIVE'}</span>
        <span>v${esc(state.version)}</span>
        <span style="margin-left:auto">${enabled.length}/${state.sites.length} 站点</span>
      </div>
    </div>
  `;
  drawer.querySelectorAll('[data-drawer-nav]').forEach((btn) => {
    btn.addEventListener('click', () => {
      vibrate(6);
      closeDrawer();
      const id = btn.dataset.drawerNav;
      if (id === 'favorites') goFn('me', { tab: 'favorites' });
      else if (id === 'history') goFn('me', { tab: 'history' });
      else goFn(id, {});
    });
  });
  drawer.querySelectorAll('[data-site-quick]').forEach((btn) => {
    btn.addEventListener('click', () => {
      vibrate(6);
      closeDrawer();
      const id = btn.dataset.siteQuick;
      goFn('discover', id === 'all' ? {} : { site: id });
    });
  });
  drawer.querySelectorAll('[data-drawer-account]').forEach((btn) => {
    btn.addEventListener('click', () => {
      vibrate(6);
      closeDrawer();
      goFn('settings', { section: 'sites' });
    });
  });
  drawer.querySelector('[data-shell="close-drawer"]')?.addEventListener('click', closeDrawer);
  updateDrawerActive();
}

function updateDrawerActive() {
  const drawer = $('#drawer');
  if (!drawer) return;
  const activeSite = currentRoute.name === 'discover' ? currentRoute.params.site || 'all' : null;
  drawer.querySelectorAll('[data-site-quick]').forEach((b) => b.classList.toggle('active', b.dataset.siteQuick === (activeSite || '')));
  const meTab = currentRoute.params.tab || 'favorites';
  drawer.querySelectorAll('[data-drawer-nav]').forEach((b) => {
    const id = b.dataset.drawerNav;
    let active = false;
    if (id === 'favorites') active = currentRoute.name === 'me' && meTab === 'favorites';
    else if (id === 'history') active = currentRoute.name === 'me' && meTab === 'history';
    else active = currentRoute.name === id;
    b.classList.toggle('active', active);
  });
}

export function openDrawer() {
  if (drawerOpen) return;
  drawerOpen = true;
  renderDrawer();
  const scrim = $('#scrim');
  const drawer = $('#drawer');
  scrim?.classList.add('show');
  drawer?.classList.add('open');
  drawer?.setAttribute('aria-hidden', 'false');
  vibrate(6);
}
export function closeDrawer() {
  if (!drawerOpen) return;
  drawerOpen = false;
  $('#scrim')?.classList.remove('show');
  $('#drawer')?.classList.remove('open');
  $('#drawer')?.setAttribute('aria-hidden', 'true');
}
export const isDrawerOpen = () => drawerOpen;

/* 抽屉交互：点遮罩关闭、下拉手势、边缘右滑打开 */
function bindGlobal() {
  $('#scrim')?.addEventListener('click', closeDrawer);

  let startX = 0, startY = 0, tracking = false, dragging = false;
  const drawer = () => $('#drawer');
  document.addEventListener('touchstart', (e) => {
    if (e.touches.length !== 1) return;
    const t = e.touches[0];
    startX = t.clientX; startY = t.clientY;
    tracking = true; dragging = false;
    if (!drawerOpen && startX < 24) {
      // 记录边缘滑动起点
    } else if (drawerOpen) {
      // 从抽屉区域开始才允许拖拽关闭
      if (e.target.closest('#drawer')) dragging = true;
    }
  }, { passive: true });

  document.addEventListener('touchmove', (e) => {
    if (!tracking || e.touches.length !== 1) return;
    const t = e.touches[0];
    const dx = t.clientX - startX;
    const dy = t.clientY - startY;
    if (Math.abs(dy) > Math.abs(dx) + 8) { tracking = false; return; }
    if (!drawerOpen && startX < 24 && dx > 18) {
      // 边缘右滑 → 打开
      drawerOpen = true;
      renderDrawer();
      $('#drawer')?.classList.add('open', 'dragging');
      $('#scrim')?.classList.add('show');
      startX = t.clientX; // 重置基准
      dragging = true;
      tracking = true;
      return;
    }
    if (dragging && drawerOpen) {
      const el = drawer();
      const width = el?.offsetWidth || 300;
      const offset = Math.max(-width, Math.min(0, dx));
      if (el) { el.style.transition = 'none'; el.style.transform = `translate3d(${offset}px,0,0)`; }
      if (dx < -10) e.preventDefault();
    }
  }, { passive: false });

  document.addEventListener('touchend', () => {
    if (!tracking && !dragging) return;
    const el = drawer();
    const open = el?.classList.contains('open');
    if (drawingActive(el)) {
      const m = /translate3d\((-?\d+(?:\.\d+)?)px/.exec(el?.style.transform || '');
      const offset = m ? Number(m[1]) : 0;
      if (el) { el.style.transition = ''; el.style.transform = ''; }
      if (offset < -70) closeDrawer();
    }
    tracking = false; dragging = false;
    if (el) el.classList.remove('dragging');
  });
  function drawingActive(el) { return !!el && !!el.style.transform; }

  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && drawerOpen) closeDrawer();
  });
}
