// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/search.js — 聚合搜索：大搜索框 / 标签联想 / 分站 section / 排序评级 / 无限滚动 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { go, replaceParams } from '../router.js';
import { state, enabledSites, site, siteStyle, hasCap, isBlacklisted, recentSearches, pushRecentSearch, clearRecentSearches, on } from '../store.js';
import { Masonry, siteBadge, observeImages, animateIn } from '../cards.js';
import { InfiniteLoader } from '../gestures.js';
import { skeletonGrid, skeletonRows, emptyState, errorState, inlineError, toast, actionSheet } from '../ui.js';
import { needsApiKeyHelp, apiKeyHelpButton, bindApiKeyButtons } from '../bridge.js';
import { getList, setList, clearList, listKey } from '../listcache.js';
import { esc, fmtNum, debounce, on as onEvent, clamp } from '../util.js';

const ORDERS = [
  { id: 'relevance', label: '相关度' },
  { id: 'new', label: '最新' },
  { id: 'popular', label: '最热' },
];
const GENERAL_FILTER_SITES = ['pixiv', 'rule34'];
const RATINGS = [
  { id: 'all', label: '全部评级' },
  { id: 'safe', label: 'SFW' },
  { id: 'questionable', label: 'Q' },
  { id: 'explicit', label: 'NSFW' },
];

export const view = {
  name: 'search',
  render(ctx) {
    const viewEl = document.getElementById('view');
    const searchSites = enabledSites().filter((s) => hasCap(s.id, 'SEARCH'));
    const st = {
      q: ctx.params.q || '',
      activeSite: ctx.params.sites && ctx.params.sites !== 'all' ? ctx.params.sites : 'all',
      order: ORDERS.some((o) => o.id === ctx.params.order) ? ctx.params.order : 'relevance',
      rating: 'all',
      page: 1,
      hasMore: false,
      loading: false,
      destroyed: false,
      sections: [],
      query: '',
      masonry: null,
      loader: null,
      lastTotal: 0,
      suggestOpen: false,
    };

    const cacheKey = () => listKey('search', {
      ...(st.q ? { q: st.q } : {}),
      ...(st.activeSite === 'all' ? {} : { sites: st.activeSite }),
      ...(st.order === 'relevance' ? {} : { order: st.order }),
    });

    ctx.topbar({
      title: '聚合搜索',
      sub: `${searchSites.length} 个站点同时搜索`,
      back: false,
      actions: [{ icon: 'settings', label: '设置', onTap: () => go('settings') }],
    });

    const el = document.createElement('div');
    el.className = 'page search-page';
    el.innerHTML = `
      <div class="search-header">
        <div class="search-hero" data-hero>
          <h1 class="search-title">搜索<span class="grad-text">整个兽圈</span></h1>
          <p class="search-sub">一次输入，同时检索 ${searchSites.length} 个站点的插画、小说与标签。</p>
        </div>
        <form class="search-form" data-form role="search">
          <div class="field search-field">
            ${icon('search', 19)}
            <input type="search" inputmode="search" enterkeyhint="search" autocomplete="off" data-input
              placeholder="搜索作品、标签、画师…" value="${esc(st.q)}" aria-label="搜索关键词">
            <button type="button" class="search-clear" data-clear aria-label="清空" ${st.q ? '' : 'hidden'}>${icon('close', 16)}</button>
          </div>
          <button type="submit" class="btn btn-primary search-submit" aria-label="搜索">${icon('search', 18)}</button>
        </form>
        <div class="suggest-panel" data-suggest hidden></div>
      </div>
      <div class="search-body" data-body></div>
    `;

    const input = el.querySelector('[data-input]');
    const clearBtn = el.querySelector('[data-clear]');
    const suggestEl = el.querySelector('[data-suggest]');
    const bodyEl = el.querySelector('[data-body]');
    const formEl = el.querySelector('[data-form]');
    const heroEl = el.querySelector('[data-hero]');

    let suggestCache = [];

    /* ═══════ 搜索框交互 ═══════ */
    formEl.addEventListener('submit', (e) => {
      e.preventDefault();
      runSearch(input.value.trim());
    });
    input.addEventListener('input', () => {
      clearBtn.hidden = !input.value;
      if (input.value.trim()) fetchSuggestions(input.value.trim());
      else hideSuggest();
    });
    input.addEventListener('focus', () => {
      if (input.value.trim()) fetchSuggestions(input.value.trim());
    });
    document.addEventListener('click', onDocClick);
    function onDocClick(e) {
      if (!el.contains(e.target)) hideSuggest();
    }
    clearBtn.addEventListener('click', () => {
      input.value = '';
      clearBtn.hidden = true;
      input.focus();
      hideSuggest();
    });

    const tagSite = () => (st.activeSite !== 'all' ? st.activeSite : (searchSites.find((x) => hasCap(x.id, 'TAGS'))?.id || ''));
    const fetchSuggestions = debounce(async (q) => {
      try {
        const { tags } = await api.tags({ site: tagSite(), q });
        if (st.destroyed) return;
        suggestCache = tags || [];
        renderSuggestions(q);
      } catch { /* 联想失败静默 */ }
    }, 200);

    function renderSuggestions(q) {
      if (!suggestCache.length) { hideSuggest(); return; }
      suggestEl.innerHTML = `
        <button class="suggest-row suggest-go" data-suggest-q="${esc(q)}">
          <span class="suggest-icon">${icon('search', 16)}</span>
          <span class="grow">搜索 “<b>${esc(q)}</b>”</span>
          ${icon('chevronRight', 15)}
        </button>
        <div class="suggest-label">${icon('hash', 12)}标签联想</div>
        ${suggestCache.slice(0, 8).map((t) => `<button class="suggest-row" data-suggest-tag="${esc(t.name)}">
          <span class="suggest-icon tag">#</span>
          <span class="grow ellipsis">${esc(t.name)}</span>
          <span class="suggest-count">${fmtNum(t.count)}</span>
          ${icon('arrowUpRight', 14)}
        </button>`).join('')}`;
      suggestEl.hidden = false;
      st.suggestOpen = true;
      suggestEl.querySelectorAll('[data-suggest-q]').forEach((b) => b.addEventListener('click', () => {
        input.value = b.dataset.suggestQ;
        hideSuggest();
        runSearch(b.dataset.suggestQ);
      }));
      suggestEl.querySelectorAll('[data-suggest-tag]').forEach((b) => b.addEventListener('click', () => {
        input.value = b.dataset.suggestTag;
        hideSuggest();
        runSearch(b.dataset.suggestTag);
      }));
    }
    function hideSuggest() {
      suggestEl.hidden = true;
      st.suggestOpen = false;
    }

    /* ═══════ 搜索主流程 ═══════ */
    async function runSearch(q) {
      hideSuggest();
      if (!q) {
        st.q = '';
        st.sections = [];
        replaceParams({ q: undefined, sites: st.activeSite === 'all' ? undefined : st.activeSite });
        renderLanding();
        return;
      }
      st.q = q;
      pushRecentSearch(q);
      st.page = 1;
      st.sections = [];
      replaceParams({ q, sites: st.activeSite === 'all' ? undefined : st.activeSite, order: st.order === 'relevance' ? undefined : st.order });
      if (heroEl) { heroEl.remove(); }
      st.loading = true;
      if (st.loader) { st.loader.destroy(); st.loader = null; }
      bodyEl.innerHTML = `<div class="search-loading">${skeletonGrid(6)}</div>`;
      await fetchResults(true);
    }

    async function fetchResults(reset) {
      if (!st.q) return;
      st.loading = true;
      const page = reset ? 1 : st.page + 1;
      try {
        const sitesParam = st.activeSite === 'all'
          ? searchSites.map((s) => s.id).join(',')
          : st.activeSite;
        const resp = await api.search({ q: st.q, sites: sitesParam, order: st.order, page, limit: 24 });
        if (st.destroyed) return;
        let sections = (resp.sections || []).filter((s) => s && s.site);
        st.sections = sections;
        st.page = page;
        st.hasMore = st.activeSite !== 'all' && sections.some((s) => s.hasMore);
        if (reset) renderResults(resp.query || st.q);
        else appendMoreResults();
        setList(cacheKey(), {
          sections: st.sections, page: st.page, hasMore: st.hasMore,
          q: st.q, activeSite: st.activeSite, order: st.order, rating: st.rating,
        });
      } catch (e) {
        if (st.destroyed) return;
        if (reset) {
          bodyEl.innerHTML = errorState({ title: '搜索失败', desc: e.message || '网络开小差了', retryAction: 'retry-search' });
          bindRetry();
        } else {
          toast(e.message || '加载更多失败', { type: 'error' });
        }
      } finally {
        st.loading = false;
      }
    }

    function bindRetry() {
      bodyEl.querySelector('[data-action="retry-search"]')?.addEventListener('click', () => fetchResults(true));
    }

    function furryFilterActive(siteId) {
      return state.config?.furryOnly !== false && GENERAL_FILTER_SITES.includes(siteId);
    }

    function filterByRating(items) {
      if (st.rating === 'all') return items;
      return items.filter((it) => {
        const r = it.rating || 'safe';
        if (st.rating === 'questionable') return r === 'questionable';
        return r === st.rating;
      });
    }

    function siteTabsHTML(sections) {
      const tabs = [{ id: 'all', name: '全部', total: sections.reduce((a, s) => a + (s.items?.length || 0), 0) }];
      for (const s of searchSites) {
        const sec = sections.find((x) => x.site === s.id);
        tabs.push({ id: s.id, name: s.name, total: sec?.total ?? sec?.items?.length ?? 0, color: s.color });
      }
      return tabs.map((t) => `<button class="chip site-chip ${st.activeSite === t.id ? 'active' : ''}" data-site-tab="${esc(t.id)}" ${t.color ? `style="--sc:${t.color}"` : ''}>
        ${t.id === 'all' ? icon('layers', 13) : '<span class="site-dot"></span>'}${esc(t.name)}
        ${t.id !== 'all' && t.total ? `<span class="chip-count">${fmtNum(t.total)}</span>` : ''}
      </button>`).join('');
    }

    function renderResults(query) {
      const withItems = st.sections.filter((s) => s.items?.length);
      const errors = st.sections.filter((s) => s.error);
      const totalShown = withItems.reduce((a, s) => a + s.items.length, 0);
      st.lastTotal = totalShown;
      const isSingle = st.activeSite !== 'all';

      if (!withItems.length) {
        bodyEl.innerHTML = `
          <div class="search-tabs"><div class="chip-scroller">${siteTabsHTML(st.sections)}</div></div>
          ${emptyState({
            illu: 'search',
            title: `没有找到 “${query}”`,
            desc: errors.length ? errors.map((e) => `${site(e.site).name}: ${e.error}`).join('；') : '换个关键词试试，或者检查站点筛选与标签拼写。',
            actions: errors.filter((e) => needsApiKeyHelp(e.site, e.error)).map((e) => apiKeyHelpButton(e.site, 'btn btn-primary')).join('')
              + `<button class="btn btn-glass" data-try="fox">#fox</button>
              <button class="btn btn-glass" data-try="dragon">#dragon</button>
              <button class="btn btn-glass" data-try="兽人">#兽人</button>`,
          })}`;
        bindResultControls();
        return;
      }

      bodyEl.innerHTML = `
        <div class="search-tabs"><div class="chip-scroller">${siteTabsHTML(st.sections)}</div></div>
        ${(() => {
          const helpErrors = errors.filter((e) => needsApiKeyHelp(e.site, e.error));
          return helpErrors.length ? `<div class="search-help-row">${icon('alert-circle', 16)}
            <span class="grow">${esc(site(helpErrors[0].site).name)}：${esc(helpErrors[0].error)}</span>
            ${apiKeyHelpButton(helpErrors[0].site, 'btn btn-sm btn-primary')}
          </div>` : '';
        })()}
        <div class="search-summary">
          <span><b>${fmtNum(st.lastTotal)}</b> 件结果 · “${esc(query)}”</span>
          ${furryFilterActive(st.activeSite) ? `<span class="filter-note">${icon('shield', 12)}已过滤非兽人内容</span>` : ''}
          <div class="search-filters">
            <button class="chip filter-chip ${st.rating !== 'all' ? 'active' : ''}" data-rating-open>
              ${icon('filter', 13)}${RATINGS.find((r) => r.id === st.rating).label}
            </button>
          </div>
        </div>
        <div class="chip-scroller search-sort">
          ${ORDERS.map((o) => `<button class="chip sort-chip ${st.order === o.id ? 'active' : ''}" data-order="${o.id}">${o.label}</button>`).join('')}
        </div>
        <div class="search-results" data-results></div>
        ${isSingle ? '<div class="feed-sentinel" data-sentinel></div>' : ''}
      `;
      const resultsEl = bodyEl.querySelector('[data-results]');
      if (isSingle) {
        const grid = document.createElement('div');
        grid.className = 'search-masonry';
        resultsEl.appendChild(grid);
        st.masonry = new Masonry(grid, { gap: 12, minColW: 168 });
        const items = filterByRating(st.sections[0]?.items || []).filter((it) => !isBlacklisted(it));
        st.masonry.addMany(items);
        requestAnimationFrame(() => { observeImages(grid); animateIn(st.masonry.nodes, 16, 200); });
        const sentinel = bodyEl.querySelector('[data-sentinel]');
        st.loader = new InfiniteLoader({
          sentinel,
          viewEl,
          load: async () => { await fetchResults(false); return st.hasMore; },
        });
      } else {
        // 分站 section
        for (const sec of withItems) {
          const items = filterByRating(sec.items).filter((it) => !isBlacklisted(it));
          if (!items.length) continue;
          const section = document.createElement('section');
          section.className = 'search-section';
          const shown = items.slice(0, 6);
          section.innerHTML = `
            <div class="section-head">
              <div class="site-head">
                <span class="site-dot" style="--sc:${site(sec.site).color}"></span>
                <span class="name">${esc(site(sec.site).name)}</span>
                <span class="count">${fmtNum(sec.total ?? sec.items.length)} 件</span>
                ${furryFilterActive(sec.site) ? `<span class="filter-note mini">${icon('shield', 11)}已过滤非兽人</span>` : ''}
              </div>
              ${(sec.total ?? sec.items.length) > shown.length ? `<button class="link-more" data-more-site="${esc(sec.site)}">查看全部${icon('chevronRight', 14)}</button>` : ''}
            </div>
            <div class="search-section-grid" data-grid="${esc(sec.site)}"></div>`;
          resultsEl.appendChild(section);
          const grid = section.querySelector(`[data-grid="${CSS.escape(sec.site)}"]`);
          const m = new Masonry(grid, { gap: 12, minColW: 152 });
          m.addMany(shown);
          requestAnimationFrame(() => { observeImages(grid); animateIn(m.nodes, 18, 200); });
        }
      }
      bindResultControls();
    }

    function appendMoreResults() {
      if (!st.masonry) return;
      const items = filterByRating(st.sections[0]?.items || []).filter((it) => !isBlacklisted(it));
      st.masonry.addMany(items);
      requestAnimationFrame(() => { observeImages(el); });
      if (!st.hasMore) st.loader?.markEnd();
    }

    function bindResultControls() {
      bodyEl.querySelectorAll('[data-site-tab]').forEach((b) => b.addEventListener('click', () => {
        const id = b.dataset.siteTab;
        if (id === st.activeSite) return;
        st.activeSite = id;
        st.page = 1;
        if (st.loader) { st.loader.destroy(); st.loader = null; }
        replaceParams({ q: st.q, sites: id === 'all' ? undefined : id });
        fetchResults(true);
      }));
      bodyEl.querySelectorAll('[data-order]').forEach((b) => b.addEventListener('click', () => {
        if (st.order === b.dataset.order) return;
        st.order = b.dataset.order;
        replaceParams({ q: st.q, order: st.order === 'relevance' ? undefined : st.order });
        fetchResults(true);
      }));
      bodyEl.querySelectorAll('[data-rating-open]').forEach((b) => b.addEventListener('click', () => {
        actionSheet({
          title: '按评级筛选',
          actions: RATINGS.map((r) => ({
            icon: r.id === 'all' ? 'layers' : r.id === 'safe' ? 'shield' : r.id === 'questionable' ? 'alertCircle' : 'flame',
            label: r.label,
            hint: st.rating === r.id ? '当前' : '',
            onTap: () => {
              if (st.rating === r.id) return;
              st.rating = r.id;
              fetchResults(true);
            },
          })),
        });
      }));
      bodyEl.querySelectorAll('[data-more-site]').forEach((b) => b.addEventListener('click', () => {
        st.activeSite = b.dataset.moreSite;
        st.page = 1;
        replaceParams({ q: st.q, sites: st.activeSite });
        fetchResults(true);
      }));
      bodyEl.querySelectorAll('[data-try]').forEach((b) => b.addEventListener('click', () => {
        input.value = b.dataset.try;
        runSearch(b.dataset.try);
      }));
      bindApiKeyButtons(bodyEl);
      bindRetry();
    }

    /* ═══════ 落地页 ═══════ */
    async function renderLanding() {
      heroEl && (heroEl.style.display = '');
      st.loading = false;
      const recent = recentSearches();
      bodyEl.innerHTML = `
        <div class="landing-block" data-trends>${skeletonRows(2)}</div>
        ${recent.length ? `<div class="landing-block">
          <div class="landing-title">${icon('history', 15)}最近搜索
            <button class="section-mini-btn" data-clear-recent>清除</button>
          </div>
          <div class="chip-scroller">${recent.map((q) => `<button class="chip" data-recent="${esc(q)}">${esc(q)}</button>`).join('')}</div>
        </div>` : ''}
        <div class="landing-block">
          <div class="landing-title">${icon('layers', 15)}搜索范围</div>
          <div class="search-site-cards">
            ${searchSites.map((s) => `<button class="search-site-card" data-jump-site="${esc(s.id)}" style="--sc:${s.color}">
              <span class="site-dot"></span>
              <b>${esc(s.name)}</b>
              <span class="caps">${s.caps.includes('NOVEL') ? '插画 + 小说' : '插画'}</span>
              ${icon('chevronRight', 15)}
            </button>`).join('')}
          </div>
        </div>
        <div class="landing-tip">${icon('sparkles', 14)}小提示：点击作品上的标签可以直接搜索同标签作品</div>
      `;
      bodyEl.querySelectorAll('[data-recent]').forEach((b) => b.addEventListener('click', () => { input.value = b.dataset.recent; runSearch(b.dataset.recent); }));
      bodyEl.querySelector('[data-clear-recent]')?.addEventListener('click', () => { clearRecentSearches(); renderLanding(); });
      bodyEl.querySelectorAll('[data-jump-site]').forEach((b) => b.addEventListener('click', () => {
        st.activeSite = b.dataset.jumpSite;
        const chip = [...bodyEl.querySelectorAll('[data-site-tab]')].find((x) => x.dataset.siteTab === st.activeSite);
        chip?.click();
      }));
      try {
        const { tags } = await api.tags({ site: tagSite(), q: '' });
        if (st.destroyed) return;
        const top = (tags || []).slice(0, 10);
        const trends = bodyEl.querySelector('[data-trends]');
        if (trends) trends.innerHTML = `
          <div class="landing-title">${icon('flame', 15)}大家都在搜
            <span class="faint tiny" style="margin-left:auto;font-weight:500">实时标签热度</span>
          </div>
          <div class="hot-tag-cloud">${top.map((t, i) => `<button class="hot-tag" data-hot="${esc(t.name)}" style="animation-delay:${i * 22}ms">
            <span class="hot-idx">${String(i + 1).padStart(2, '0')}</span>
            <span class="hot-name">#${esc(t.name)}</span>
            <span class="hot-count">${fmtNum(t.count)}</span>
          </button>`).join('')}</div>`;
        bodyEl.querySelectorAll('[data-hot]').forEach((b) => b.addEventListener('click', () => {
          input.value = b.dataset.hot;
          runSearch(b.dataset.hot);
        }));
      } catch {
        bodyEl.querySelector('[data-trends]')?.remove?.();
      }
    }

    /* ═══════ 初始化 ═══════ */
    const offFav = on('favorites', () => {});
    ctx.onCleanup(() => {
      st.destroyed = true;
      st.loader?.destroy();
      st.masonry?.destroy();
      document.removeEventListener('click', onDocClick);
      offFav();
    });

    if (st.q) {
      input.value = st.q;
      clearBtn.hidden = false;
      heroEl.remove();
      const cached = getList(cacheKey());
      if (cached?.sections?.length) {
        st.sections = cached.sections;
        st.page = cached.page || 1;
        st.hasMore = !!cached.hasMore;
        if (cached.rating) st.rating = cached.rating;
        if (cached.order) st.order = cached.order;
        renderResults(st.q);
      } else {
        fetchResults(true);
      }
    } else {
      renderLanding();
    }
    return el;
  },
};
