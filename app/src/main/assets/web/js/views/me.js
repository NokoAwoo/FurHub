// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/me.js — 我的：收藏 / 历史 / 本地标签黑名单 / 账号状态 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { go, navAttr, replaceParams } from '../router.js';
import {
  state, site, siteStyle, authOf, loggedInSites, enabledSites, hasCap, on as onStore, updateConfig,
  isBlacklisted, toggleFavorite, setAuthStatus,
} from '../store.js';
import { Masonry, makeCard, observeImages, animateIn, siteBadge } from '../cards.js';
import { emptyState, errorState, skeletonRows, skeletonGrid, toast, confirmSheet, openSheet } from '../ui.js';
import { esc, fmtNum, fmtTime, debounce, clamp } from '../util.js';

const TABS = [
  { id: 'favorites', label: '收藏', icon: 'heart' },
  { id: 'history', label: '历史', icon: 'history' },
  { id: 'blacklist', label: '标签黑名单', icon: 'shield' },
];

export const view = {
  name: 'me',
  render(ctx) {
    const tab = TABS.some((t) => t.id === ctx.params.tab) ? ctx.params.tab : 'favorites';
    const st = { tab, destroyed: false, masonry: null, historyLoaded: false };
    const viewEl = document.getElementById('view');
    ctx.topbar({
      title: '我的',
      sub: '本地资料库与偏好',
      back: false,
      actions: [
        { icon: 'settings', label: '设置', onTap: () => go('settings') },
      ],
    });

    const el = document.createElement('div');
    el.className = 'page me-page';
    el.innerHTML = `
      <div class="me-hero">
        <div class="me-avatar">
          <img class="me-avatar-img" src="img/app-icon.png" alt="" onerror="this.remove()">
          <span class="me-avatar-fb">F</span>
          <span class="me-status-dot"></span>
        </div>
        <div class="me-info grow">
          <h1 class="me-name">本地旅行者</h1>
          <div class="me-sub">${icon('shield', 12)} 数据保存在本地 · 无需账号</div>
        </div>
      </div>
      <div class="me-stats">
        <button class="me-stat" data-jump="favorites"><b data-c-fav>${state.favorites.length}</b><span>收藏</span></button>
        <button class="me-stat" data-jump="history"><b data-c-hist>—</b><span>历史</span></button>
        <button class="me-stat" data-jump="blacklist"><b data-c-bl>${state.config.blacklistTags?.length || 0}</b><span>屏蔽标签</span></button>
      </div>
      <div class="me-account-card">
        <div class="row-between">
          <div class="row gap-8"><span class="me-account-dot"></span><b class="small">站点账号</b></div>
          <button class="section-mini-btn" data-manage-sites>管理${icon('chevronRight', 13)}</button>
        </div>
        <div class="me-account-row">
          ${state.sites.filter((s) => s.loginModes?.length).map((s) => {
            const a = authOf(s.id);
            return `<button class="me-account-site" data-account-site="${esc(s.id)}" style="--sc:${s.color}">
              <span class="site-dot"></span>
              <span class="account-name">${esc(s.name)}</span>
              <span class="status ${a.loggedIn ? 'on' : 'off'}"></span>
            </button>`;
          }).join('')}
        </div>
      </div>
      <div class="mini-tabs me-tabs" role="tablist">
        ${TABS.map((t) => `<button class="mini-tab ${tab === t.id ? 'active' : ''}" data-tab="${t.id}" role="tab" aria-selected="${tab === t.id}">${icon(t.icon, 15)}${t.label}</button>`).join('')}
      </div>
      <div class="me-body" data-body></div>
      <div class="me-foot-note">${icon('cloudOff', 13)} 收藏与浏览历史保存在本机服务，卸载 App 会清除</div>
    `;
    const bodyEl = el.querySelector('[data-body]');
        el.querySelector('[data-manage-sites]')?.addEventListener('click', () => go('settings', { section: 'sites' }));
    el.querySelectorAll('[data-account-site]').forEach((b) => b.addEventListener('click', () => go('settings', { section: 'sites', site: b.dataset.accountSite })));
    el.querySelectorAll('[data-jump]').forEach((b) => b.addEventListener('click', () => switchTab(b.dataset.jump)));
    el.querySelectorAll('[data-tab]').forEach((b) => b.addEventListener('click', () => switchTab(b.dataset.tab)));

    function switchTab(next) {
      if (!TABS.some((t) => t.id === next)) return;
      st.tab = next;
      el.querySelectorAll('[data-tab]').forEach((b) => {
        const on = b.dataset.tab === next;
        b.classList.toggle('active', on);
        b.setAttribute('aria-selected', String(on));
      });
      replaceParams({ tab: next === 'favorites' ? undefined : next });
      renderTab();
    }

    function renderTab() {
      st.masonry?.destroy(); st.masonry = null;
      if (st.tab === 'favorites') renderFavorites();
      else if (st.tab === 'history') renderHistory();
      else renderBlacklist();
    }

    /* ── 收藏 ─────────────────────────────────────────── */
    function renderFavorites() {
      if (!state.favorites.length) {
        bodyEl.innerHTML = emptyState({
          illu: 'favorites',
          title: '还没有收藏',
          desc: '在作品详情点一下爱心，作品就会出现在这里。',
          actions: `<button class="btn btn-primary" data-go-discover>${icon('compass', 17)}去发现页逛逛</button>`,
        });
        bodyEl.querySelector('[data-go-discover]')?.addEventListener('click', () => go('discover'));
        return;
      }
      bodyEl.innerHTML = `<div class="me-fav-head"><span class="tiny faint">${state.favorites.length} 件收藏</span>
        <span class="tiny faint">${icon('heart', 12)} 点右下角爱心移除</span></div>
        <div class="me-grid" data-grid></div>`;
      const grid = bodyEl.querySelector('[data-grid]');
      st.masonry = new Masonry(grid, { gap: 12, minColW: 168 });
      for (const item of state.favorites) {
        if (isBlacklisted(item)) continue;
        const node = makeCard(item, {
          badgeExtra: `<button class="card-fav-remove" data-remove-fav="${esc(item.site)}|${esc(item.id)}" aria-label="取消收藏">${icon('heartFill', 15)}</button>`,
        });
        if (!node) continue;
        st.masonry.add(item, node);
        const removeBtn = node.querySelector('[data-remove-fav]');
        removeBtn?.addEventListener('click', async (e) => {
          e.preventDefault(); e.stopPropagation();
          try {
            await toggleFavorite(item);
            toast('已取消收藏', { type: 'success', duration: 1200 });
            renderFavorites();
            updateCounts();
          } catch (err) { toast(err.message || '操作失败', { type: 'error' }); }
        });
      }
      requestAnimationFrame(() => { observeImages(grid); animateIn(st.masonry.nodes, 16, 200); });
    }

    /* ── 历史 ─────────────────────────────────────────── */
    async function renderHistory() {
      bodyEl.innerHTML = skeletonRows(4);
      try {
        const resp = await api.history();
        if (st.destroyed) return;
        const items = resp.items || [];
        updateCounts(items.length);
        if (!items.length) {
          bodyEl.innerHTML = emptyState({
            illu: 'history',
            title: '还没有浏览记录',
            desc: '打开任意作品详情，就会自动记录在这里（最多 300 条）。',
            actions: `<button class="btn btn-primary" data-go-discover>${icon('compass', 17)}去发现页</button>`,
          });
          bodyEl.querySelector('[data-go-discover]')?.addEventListener('click', () => go('discover'));
          return;
        }
        bodyEl.innerHTML = `
          <div class="history-head"><span class="tiny faint">最近 ${items.length} 条浏览</span>
            <button class="section-mini-btn" data-refresh-history>${icon('refresh', 13)}刷新</button></div>
          <div class="history-list">
            ${items.map((it, i) => `<a class="history-row" ${navAttr('post', { site: it.site, id: it.id })} style="animation-delay:${Math.min(i * 18, 260)}ms">
              <span class="history-thumb media">
                <span class="media-skel skel"></span>
                <img class="lazy" data-src="${esc(it.thumbnail || it.preview || '')}" alt="" loading="lazy">
              </span>
              <span class="history-main">
                <span class="history-title clamp-2">${esc(it.title || '无题作品')}</span>
                <span class="history-meta">${siteBadge(it.site)}<span class="faint tiny">${esc(it.author?.name || '')}</span></span>
              </span>
              <span class="history-arrow">${icon('chevronRight', 17)}</span>
            </a>`).join('')}
          </div>`;
        observeImages(bodyEl);
        bodyEl.querySelector('[data-refresh-history]')?.addEventListener('click', renderHistory);
      } catch (e) {
        if (st.destroyed) return;
        bodyEl.innerHTML = errorState({ title: '历史加载失败', desc: e.message || '网络开小差了', retryAction: 'retry-history' });
        bodyEl.querySelector('[data-action="retry-history"]')?.addEventListener('click', renderHistory);
      }
    }

    /* ── 标签黑名单 ───────────────────────────────────── */
    function renderBlacklist() {
      const list = state.config.blacklistTags || [];
      bodyEl.innerHTML = `
        <div class="bl-explain">${icon('shield', 16)}<span>被屏蔽标签的作品会在所有列表中被隐藏。支持按站点标签的原始语言填写。</span></div>
        <form class="field bl-field" data-bl-form>
          ${icon('hash', 17)}
          <input data-bl-input placeholder="输入标签，如 gore / 血腥 / guro" autocomplete="off" enterkeyhint="done" aria-label="添加屏蔽标签">
          <button type="submit" class="btn btn-sm btn-primary">屏蔽</button>
        </form>
        <div class="bl-suggest" data-bl-suggest></div>
        <div class="bl-list">
          ${list.length ? list.map((t) => `<span class="bl-chip"><span class="hash">#</span>${esc(t)}<button data-bl-remove="${esc(t)}" aria-label="移除 ${esc(t)}">${icon('close', 13)}</button></span>`).join('') : `<div class="bl-empty">${icon('shield', 22)}<span>还没有屏蔽任何标签</span></div>`}
        </div>
        ${list.length ? `<button class="btn btn-ghost btn-block mt-16" data-bl-clear>${icon('trash', 16)}清空黑名单</button>` : ''}
      `;
      const input = bodyEl.querySelector('[data-bl-input]');
      const suggestEl = bodyEl.querySelector('[data-bl-suggest]');
      const save = (tags) => {
        updateConfig({ blacklistTags: tags });
        updateCounts();
        toast(tags.length ? '黑名单已更新' : '黑名单已清空', { type: 'success', duration: 1400 });
        renderBlacklist();
      };
      const addTag = (raw) => {
        const t = String(raw || '').trim().replace(/^#/, '').toLowerCase();
        if (!t) return;
        const cur = state.config.blacklistTags || [];
        if (cur.some((x) => x.toLowerCase() === t)) { toast('已经在黑名单里了', { type: 'info' }); return; }
        save([...cur, t]);
      };
      bodyEl.querySelector('[data-bl-form]')?.addEventListener('submit', (e) => { e.preventDefault(); addTag(input.value); });
      bodyEl.querySelectorAll('[data-bl-remove]').forEach((b) => b.addEventListener('click', () => {
        save((state.config.blacklistTags || []).filter((t) => t !== b.dataset.blRemove));
      }));
      bodyEl.querySelector('[data-bl-clear]')?.addEventListener('click', async () => {
        const ok = await confirmSheet({ title: '清空黑名单', message: '所有被屏蔽的标签都会被移除，确认吗？', confirmText: '清空', danger: true });
        if (ok) save([]);
      });
      const tagSite = enabledSites().find((x) => hasCap(x.id, 'TAGS'))?.id || '';
      const suggest = debounce(async (q) => {
        try {
          const { tags } = await api.tags({ site: tagSite, q });
          if (st.destroyed) return;
          const cur = new Set((state.config.blacklistTags || []).map((x) => x.toLowerCase()));
          const picks = (tags || []).filter((t) => !cur.has(t.name.toLowerCase())).slice(0, 8);
          suggestEl.innerHTML = picks.length ? `<div class="tiny faint" style="margin:2px 0 6px">点击快速加入</div>
            <div class="row wrap gap-6">${picks.map((t) => `<button class="chip bl-sug-chip" data-bl-add="${esc(t.name)}">#${esc(t.name)}</button>`).join('')}</div>` : '';
          suggestEl.querySelectorAll('[data-bl-add]').forEach((b) => b.addEventListener('click', () => addTag(b.dataset.blAdd)));
        } catch { /* 忽略 */ }
      }, 220);
      let typing = false;
      input?.addEventListener('input', () => { typing = true; suggest(input.value.trim()); });
      input?.addEventListener('focus', () => suggest(''));
      if (!suggestEl.innerHTML) suggest('');
    }

    /* ── 统计 / 账号刷新 ───────────────────────────────── */
    function updateCounts(histCount) {
      el.querySelector('[data-c-fav]').textContent = String(state.favorites.length);
      if (histCount != null) el.querySelector('[data-c-hist]').textContent = String(histCount);
      el.querySelector('[data-c-bl]').textContent = String(state.config.blacklistTags?.length || 0);
    }
    (async () => {
      try { const resp = await api.history(); if (!st.destroyed) updateCounts((resp.items || []).length); } catch { /* 忽略 */ }
    })();
    (async () => {
      try { const a = await api.authStatus(); if (a?.sites && !st.destroyed) setAuthStatus(a.sites); } catch { /* 忽略 */ }
    })();

    const offFav = onStore('favorites', () => {
      updateCounts();
      if (st.tab === 'favorites') renderFavorites();
    });
    const offAuth = onStore('auth', () => {});
    ctx.onCleanup(() => {
      st.destroyed = true;
      st.masonry?.destroy();
      offFav(); offAuth();
    });

    renderTab();
    return el;
  },
};
