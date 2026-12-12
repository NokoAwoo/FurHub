// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/following.js — 关注流：聚合 / 按站点 / 未登录引导 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { go, replaceParams, navAttr } from '../router.js';
import { state, enabledSites, site, siteStyle, hasCap, authOf, loggedInSites, isBlacklisted, setAuthStatus, on as onStore } from '../store.js';
import { Masonry, observeImages, animateIn, siteBadge } from '../cards.js';
import { attachPullToRefresh, InfiniteLoader } from '../gestures.js';
import { skeletonGrid, emptyState, errorState, inlineError, toast } from '../ui.js';
import { esc, fmtNum, fmtTime, debounce } from '../util.js';
import { needsWebLogin, webLoginButton, bindWebLoginButtons } from '../bridge.js';
import { getList, setList, clearList, listKey } from '../listcache.js';

export const view = {
  name: 'following',
  render(ctx) {
    const viewEl = document.getElementById('view');
    const followSites = enabledSites().filter((s) => hasCap(s.id, 'FOLLOWING'));
    const st = {
      activeSite: ctx.params.site && ctx.params.site !== 'all' ? ctx.params.site : 'all',
      page: 1,
      hasMore: true,
      loading: false,
      destroyed: false,
      sections: [],
      masonry: null,
      loader: null,
      ptr: null,
    };

    ctx.topbar({
      title: '关注流',
      sub: `${followSites.length} 个站点支持`,
      back: false,
      actions: [
        { icon: 'refresh', label: '刷新', onTap: () => { reload(); } },
        { icon: 'settings', label: '账号设置', onTap: () => go('settings', { section: 'sites' }) },
      ],
    });

    const cacheKey = () => listKey('following', { ...(st.activeSite === 'all' ? {} : { site: st.activeSite }) });
    const cached = getList(cacheKey());

    const el = document.createElement('div');
    el.className = 'page following-page';
    el.innerHTML = `
      <div class="view-head following-head">
        <div class="eyebrow">FOLLOWING FEED</div>
        <h1>关注<span class="grad-text">流</span></h1>
        <div class="sub">你关注的画师新作，跨站点聚合在一起。</div>
      </div>
      <div class="following-tabs" data-tabs></div>
      <div class="following-auth" data-auth></div>
      <div class="following-body" data-body>${skeletonGrid(4)}</div>
      <div class="feed-sentinel" data-sentinel></div>
    `;
    const tabsEl = el.querySelector('[data-tabs]');
    const authEl = el.querySelector('[data-auth]');
    const bodyEl = el.querySelector('[data-body]');
    const sentinel = el.querySelector('[data-sentinel]');

    function renderTabs() {
      tabsEl.innerHTML = `<div class="chip-scroller">
        <button class="chip site-chip ${st.activeSite === 'all' ? 'active' : ''}" data-site-tab="all">${icon('layers', 13)}聚合</button>
        ${followSites.map((s) => {
          const a = authOf(s.id);
          return `<button class="chip site-chip ${st.activeSite === s.id ? 'active' : ''}" data-site-tab="${esc(s.id)}" style="${siteStyle(s.id)}">
            <span class="site-dot"></span>${esc(s.name)}
            ${a.loggedIn ? '' : `<span class="chip-count">未登录</span>`}
          </button>`;
        }).join('')}
      </div>`;
      tabsEl.querySelectorAll('[data-site-tab]').forEach((b) => b.addEventListener('click', () => {
        if (st.activeSite === b.dataset.siteTab) return;
        st.activeSite = b.dataset.siteTab;
        replaceParams({ site: st.activeSite === 'all' ? undefined : st.activeSite });
        st.page = 1;
        st.loader?.destroy(); st.loader = null;
        renderTabs();
        load(true);
      }));
    }

    function renderAuthCards(errors) {
      if (!errors.length) { authEl.innerHTML = ''; return; }
      authEl.innerHTML = errors.map((sec) => `<div class="follow-auth-card">
        <div class="fac-main">
          <div class="fac-title">
            <span class="site-dot" style="--sc:${site(sec.site).color}"></span>
            <b>${esc(site(sec.site).name)}</b>
          </div>
          <div class="fac-desc">${esc(sec.error || '需要登录')}</div>
        </div>
        ${needsWebLogin(sec.site, sec.error) ? webLoginButton(sec.site, 'btn btn-sm btn-primary') : `<button class="btn btn-sm btn-primary" data-login-site="${esc(sec.site)}">${icon('login', 15)}登录</button>`}
      </div>`).join('');
      bindWebLoginButtons(authEl);
      authEl.querySelectorAll('[data-login-site]').forEach((b) => b.addEventListener('click', () => go('settings', { section: 'sites', site: b.dataset.loginSite })));
    }

    async function load(reset) {
      if (st.loading || st.destroyed) return;
      st.loading = true;
      if (reset) bodyEl.innerHTML = skeletonGrid(4);
      try {
        const resp = await api.following({ site: st.activeSite, page: reset ? 1 : st.page + 1, limit: 30 });
        if (st.destroyed) return;
        const sections = (resp.sections || []).filter((s) => s && s.site);
        const errors = sections.filter((s) => s.error);
        renderAuthCards(errors);
        const lists = sections.filter((s) => s.items?.length);
        let items = [];
        if (st.activeSite === 'all') {
          // 按时间合并
          items = lists.flatMap((s) => s.items).sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
        } else {
          items = lists.flatMap((s) => s.items);
        }
        items = items.filter((it) => !isBlacklisted(it));
        st.hasMore = sections.some((s) => s.hasMore);
        st.sections = sections;
        if (reset) {
          bodyEl.innerHTML = '';
          if (!items.length) {
            if (loggedInSites().length === 0) {
              bodyEl.innerHTML = authEmptyState();
              bindAuthActions();
            } else if (errors.length) {
              bodyEl.innerHTML = emptyState({
                illu: 'auth',
                title: '关注流还等着你登录',
                desc: errors.map((e) => `${site(e.site).name}：${e.error}`).join('；'),
                actions: `<button class="btn btn-primary" data-go-sites>${icon('key', 17)}去登录站点</button>`,
              });
              bindAuthActions();
            } else {
              bodyEl.innerHTML = emptyState({
                illu: 'users',
                title: '关注流是空的',
                desc: '在站点里关注喜欢的画师后，他们的新作会出现在这里。',
                actions: `<button class="btn btn-primary" data-go-discover>${icon('compass', 17)}去发现页逛逛</button>`,
              });
              bindAuthActions();
            }
            if (!st.loader) initLoader();
            return;
          }
          const grid = document.createElement('div');
          grid.className = 'following-masonry';
          bodyEl.appendChild(grid);
          st.masonry = new Masonry(grid, { gap: 12, minColW: 168 });
          st.masonry.addMany(items);
          requestAnimationFrame(() => { observeImages(grid); animateIn(st.masonry.nodes, 16, 220); });
          saveFollCache(sections, items);
          if (!st.loader) initLoader();
        } else if (st.masonry) {
          st.masonry.addMany(items);
          requestAnimationFrame(() => { observeImages(bodyEl); });
          saveFollCache(sections, items);
        }
        if (!st.hasMore) st.loader?.markEnd();
        else if (st.loader) sentinel.dataset.state = '';
      } catch (e) {
        if (st.destroyed) return;
        if (reset) {
          bodyEl.innerHTML = errorState({ title: '关注流加载失败', desc: e.message || '网络开小差了', retryAction: 'retry-following' });
          bindAuthActions();
        } else toast(e.message || '加载失败', { type: 'error' });
      } finally {
        st.loading = false;
      }
    }

    function saveFollCache(sections, items) {
      if (!st.masonry) return;
      setList(cacheKey(), {
        page: st.page || 1,
        hasMore: st.hasMore,
        sections,
        items: st.masonry.items.slice(),
      });
    }

    function renderCached() {
      if (!cached?.items?.length) return false;
      st.page = cached.page || 1;
      st.hasMore = !!cached.hasMore;
      st.sections = cached.sections || [];
      const errors = st.sections.filter((x) => x.error);
      renderAuthCards(errors);
      bodyEl.innerHTML = '';
      const grid = document.createElement('div');
      grid.className = 'following-masonry';
      bodyEl.appendChild(grid);
      st.masonry = new Masonry(grid, { gap: 12, minColW: 168 });
      st.masonry.addMany(cached.items);
      requestAnimationFrame(() => observeImages(grid));
      if (st.hasMore) initLoader(); else sentinel.innerHTML = `<span class="feed-end">— 已经到底啦 —</span>`;
      return true;
    }

    function authEmptyState() {
      return `<div class="follow-auth-hero">
        <div class="follow-auth-art">${icon('users', 44)}</div>
        <div class="state-title">登录后查看关注流</div>
        <div class="state-desc">FurHub 会把你在各站关注的画师新作聚合到这里。支持 Cookie / 账号密码登录。</div>
        <div class="follow-auth-sites">
          ${followSites.map((s) => {
            const a = authOf(s.id);
            return `<button class="follow-site-row" data-go-settings="${esc(s.id)}" style="${siteStyle(s.id)}">
              <span class="site-dot"></span>
              <span class="grow">${esc(s.name)}</span>
              <span class="status ${a.loggedIn ? 'on' : 'off'}"></span>
              <span class="tiny ${a.loggedIn ? 'dim' : 'faint'}">${a.loggedIn ? esc(a.displayName || '已登录') : '去登录'}</span>
              ${icon('chevronRight', 15)}
            </button>`;
          }).join('')}
        </div>
        <button class="btn btn-primary mt-16" data-go-sites>${icon('key', 17)}前往设置登录</button>
      </div>`;
    }

    function bindAuthActions() {
      bodyEl.querySelectorAll('[data-go-sites], [data-go-settings]').forEach((b) => b.addEventListener('click', () => {
        const target = b.dataset.goSettings;
        go('settings', target ? { section: 'sites', site: target } : { section: 'sites' });
      }));
      bodyEl.querySelector('[data-go-discover]')?.addEventListener('click', () => go('discover'));
      bodyEl.querySelector('[data-action="retry-following"]')?.addEventListener('click', () => load(true));
    }

    function initLoader() {
      st.loader = new InfiniteLoader({
        sentinel,
        viewEl,
        load: async () => { await load(false); return st.hasMore; },
      });
    }

    async function reload() {
      st.page = 1;
      st.loader?.destroy(); st.loader = null;
      try {
        const a = await api.authStatus();
        if (a?.sites) setAuthStatus(a.sites);
      } catch { /* 忽略 */ }
      renderTabs();
      await load(true);
      toast('已刷新', { type: 'success', duration: 1200 });
    }

    st.ptr = attachPullToRefresh(viewEl, async () => {
      st.page = 1;
      st.loader?.destroy(); st.loader = null;
      clearList(cacheKey());
      await load(true);
    });
    const offAuth = onStore('auth', () => { renderTabs(); });
    const offFav = onStore('favorites', () => {});
    ctx.onCleanup(() => {
      st.destroyed = true;
      st.loader?.destroy(); st.ptr?.destroy(); st.masonry?.destroy();
      offAuth(); offFav();
    });

    renderTabs();
    if (loggedInSites().length === 0) {
      bodyEl.innerHTML = authEmptyState();
      bindAuthActions();
    } else if (!renderCached()) load(true);
    return el;
  },
};
