// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/novels.js — 小说列表 + 站点筛选 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { go, replaceParams, navAttr } from '../router.js';
import { enabledSites, site, siteStyle, hasCap, isBlacklisted, state } from '../store.js';
import { siteBadge, observeImages, avatarTile, statOrDash } from '../cards.js';
import { attachPullToRefresh } from '../gestures.js';
import { skeletonRows, emptyState, errorState, toast } from '../ui.js';
import { esc, fmtNum, fmtTime, debounce, stripHtml } from '../util.js';
import { getList, setList, listKey } from '../listcache.js';

export const view = {
  name: 'novels',
  render(ctx) {
    const viewEl = document.getElementById('view');
    const novelSites = enabledSites().filter((s) => hasCap(s.id, 'NOVEL'));
    const key = listKey('novels', ctx.params);
    const cached = getList(key);
    const st = {
      q: ctx.params.q || '',
      activeSite: ctx.params.site && ctx.params.site !== 'all' ? ctx.params.site : 'all',
      page: 1,
      loading: false,
      destroyed: false,
      sections: [],
      ptr: null,
      fromCache: !!cached,
    };

    ctx.topbar({
      title: '小说',
      sub: `${novelSites.length} 个站点 · 沉浸阅读`,
      back: false,
      actions: [
        { icon: 'search', label: '搜索小说', onTap: () => input?.focus() },
      ],
    });

    const el = document.createElement('div');
    el.className = 'page novels-page';
    el.innerHTML = `
      <div class="view-head novels-head">
        <div class="eyebrow">STORIES & NOVELS</div>
        <h1>读点<span class="grad-text">长故事</span></h1>
        <div class="sub">跨站小说聚合 · 沉浸阅读器 · AI 逐段翻译</div>
        <div class="novel-feature-row">
          <span class="novel-feature">${icon('translate', 13)}AI 翻译</span>
          <span class="novel-feature">${icon('type', 13)}字号主题</span>
          <span class="novel-feature">${icon('bookOpen', 13)}对照阅读</span>
        </div>
      </div>
      <div class="novels-search page-pad">
        <div class="field">
          ${icon('search', 18)}
          <input type="search" data-input placeholder="搜索小说标题、作者或标签…" value="${esc(st.q)}" enterkeyhint="search" aria-label="搜索小说">
          <button class="search-clear" data-clear ${st.q ? '' : 'hidden'} aria-label="清空">${icon('close', 15)}</button>
        </div>
      </div>
      <div class="chip-scroller novels-sites" data-sites></div>
      <div class="novels-body" data-body>${skeletonRows(5)}</div>
    `;
    const input = el.querySelector('[data-input]');
    const clearBtn = el.querySelector('[data-clear]');
    const sitesEl = el.querySelector('[data-sites]');
    const bodyEl = el.querySelector('[data-body]');
    let destroyed = false;

    function renderSites() {
      sitesEl.innerHTML = `<button class="chip site-chip ${st.activeSite === 'all' ? 'active' : ''}" data-site="all">${icon('layers', 13)}全部</button>
        ${novelSites.map((s) => `<button class="chip site-chip ${st.activeSite === s.id ? 'active' : ''}" data-site="${esc(s.id)}" style="${siteStyle(s.id)}"><span class="site-dot"></span>${esc(s.name)}</button>`).join('')}`;
      sitesEl.querySelectorAll('[data-site]').forEach((b) => b.addEventListener('click', () => {
        if (st.activeSite === b.dataset.site) return;
        st.activeSite = b.dataset.site;
        replaceParams({ site: st.activeSite === 'all' ? undefined : st.activeSite, q: st.q || undefined });
        renderSites();
        load();
      }));
    }

    const runSearch = debounce(() => {
      st.q = input.value.trim();
      replaceParams({ q: st.q || undefined, site: st.activeSite === 'all' ? undefined : st.activeSite });
      load();
    }, 420);
    input.addEventListener('input', () => { clearBtn.hidden = !input.value; runSearch(); });
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); runSearch.flush(); input.blur(); } });
    clearBtn.addEventListener('click', () => { input.value = ''; clearBtn.hidden = true; runSearch.flush(); });

    async function load() {
      if (st.loading) return;
      // 返回列表时用缓存瞬间恢复（滚动位置由 router 恢复），主动刷新才重新请求
      if (st.fromCache && cached?.sections?.length) {
        st.sections = cached.sections;
        st.fromCache = false;
        render();
        return;
      }
      st.loading = true;
      bodyEl.innerHTML = skeletonRows(5);
      try {
        const resp = await api.novels({ site: st.activeSite, q: st.q, page: st.page, limit: 24 });
        if (destroyed) return;
        st.sections = (resp.sections || []).filter((s) => s && s.site).map((sec) => ({ ...sec, page: 1 }));
        setList(key, { sections: st.sections, q: st.q, activeSite: st.activeSite });
        render();
      } catch (e) {
        if (destroyed) return;
        bodyEl.innerHTML = errorState({ title: '小说加载失败', desc: e.message || '网络开小差了', retryAction: 'retry-novels' });
        bodyEl.querySelector('[data-action="retry-novels"]')?.addEventListener('click', load);
      } finally {
        st.loading = false;
      }
    }

    function render() {
      const sections = st.sections;
      const withItems = sections.filter((s) => s.items?.length);
      if (!withItems.length) {
        bodyEl.innerHTML = emptyState({
          illu: 'novels',
          title: st.q ? `没有找到 “${st.q}”` : '还没有小说',
          desc: st.q ? '换个关键词试试，或者切换站点筛选。' : '小说站点暂时没有返回内容。',
          actions: st.q
            ? `<button class="btn btn-glass" data-clear-search>清除搜索</button>`
            : `<button class="btn btn-primary" data-retry>${icon('refresh', 17)}重新加载</button>`,
        });
        bodyEl.querySelector('[data-clear-search]')?.addEventListener('click', () => { input.value = ''; st.q = ''; load(); });
        bodyEl.querySelector('[data-retry]')?.addEventListener('click', load);
        return;
      }
      bodyEl.innerHTML = withItems.map((sec) => `
        <section class="novel-section" data-section="${esc(sec.site)}">
          <div class="section-head">
            <div class="site-head">
              <span class="site-dot" style="--sc:${site(sec.site).color}"></span>
              <span class="name">${esc(site(sec.site).name)}</span>
              <span class="count">${sectionCount(sec)}</span>
            </div>
          </div>
          <div class="novel-list">
            ${sec.items.filter((it) => !isBlacklisted(it)).map((it) => novelCard(it)).join('')}
          </div>
          ${sec.hasMore ? `<button class="novel-more" data-load-more="${esc(sec.site)}">
            <span class="loader-ring" hidden></span>
            ${sec.total == null ? '继续加载' : '加载更多'}${icon('chevronDown', 14)}
          </button>` : ''}
        </section>`).join('');
      input.classList.remove('loading');
      requestAnimationFrame(() => observeImages(bodyEl));
      bodyEl.querySelectorAll('[data-site-link]').forEach((b) => b.addEventListener('click', () => go('novel', { site: b.dataset.site, id: b.dataset.id })));
      bodyEl.querySelectorAll('[data-load-more]').forEach((btn) => btn.addEventListener('click', async () => {
        const siteId = btn.dataset.loadMore;
        const sec = st.sections.find((x) => x.site === siteId);
        if (!sec) return;
        btn.classList.add('loading');
        btn.querySelector('.loader-ring')?.removeAttribute('hidden');
        try {
          const nextPage = (sec.page || 1) + 1;
          const resp = await api.novels({ site: siteId, q: st.q, page: nextPage, limit: 24 });
          if (destroyed) return;
          const nextSec = (resp.sections || []).find((x) => x.site === siteId);
          if (nextSec?.items?.length) {
            sec.items = [...(sec.items || []), ...nextSec.items];
          }
          sec.page = nextPage;
          sec.hasMore = !!nextSec?.hasMore;
          if (nextSec?.total != null) sec.total = nextSec.total;
          setList(key, { sections: st.sections, q: st.q, activeSite: st.activeSite });
          render();
          toast(nextSec?.items?.length ? `已加载第 ${nextPage} 页` : '没有更多了', { type: 'success', duration: 1400 });
        } catch (e) {
          toast(e.message || '加载失败', { type: 'error' });
          btn.classList.remove('loading');
          btn.querySelector('.loader-ring')?.setAttribute('hidden', '');
        }
      }));
    }

    function sectionCount(sec) {
      const loaded = sec.items?.length || 0;
      if (sec.total != null) return `${fmtNum(sec.total)} 篇`;
      if (sec.hasMore) return `${loaded}+ 篇`;
      return `${loaded} 篇`;
    }

    function novelCard(n) {
      const s = site(n.site);
      return `<a class="novel-card" ${navAttr('novel', { site: n.site, id: n.id })} style="--sc:${s.color}">
        <div class="novel-cover media" style="aspect-ratio:3/4">
          <span class="media-skel skel"></span>
          <img class="lazy" data-src="${esc(n.thumbnail || n.preview || '')}" alt="" loading="lazy">
          <span class="novel-cover-fade"></span>
          <span class="novel-cover-badge">${icon('bookOpen', 11)}小说</span>
        </div>
        <div class="novel-info">
          <div class="novel-topline">${siteBadge(n.site)}<span class="novel-time">${fmtTime(n.createdAt)}</span></div>
          <h3 class="novel-title clamp-2">${esc(n.title || '无题小说')}</h3>
          <div class="novel-author">
            ${avatarTile(n.author, n.site, { cls: 'novel-avatar', lazy: true })}
            <span class="ellipsis">${esc(n.author?.name || '匿名')}</span>
          </div>
          <p class="novel-excerpt clamp-2">${esc(stripHtml(n.excerpt || ''))}</p>
          <div class="novel-footer">
            <span class="novel-stats">
              <span class="meta-mini">${icon('eye', 11)}${statOrDash(n.viewCount)}</span>
              <span class="meta-mini">${icon('heart', 11)}${statOrDash(n.favCount)}</span>
            </span>
            <span class="novel-read">阅读${icon('chevronRight', 13)}</span>
          </div>
        </div>
      </a>`;
    }

    function refresh() {
      st.page = 1;
      st.fromCache = false;
      clearListSafe(key);
      return load();
    }
    function clearListSafe(k) { try { import('../listcache.js').then((m) => m.clearList(k)); } catch { /* 忽略 */ } }
    st.ptr = attachPullToRefresh(viewEl, refresh);
    ctx.onCleanup(() => { destroyed = true; st.ptr?.destroy(); });
    renderSites();
    load();
    return el;
  },
};
