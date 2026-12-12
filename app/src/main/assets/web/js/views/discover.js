// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/discover.js — 发现流：热门/最新/榜单 · 时间范围 · 站点筛选 · 瀑布流 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { go, replaceParams } from '../router.js';
import {
  state, enabledSites, site, siteStyle, hasCap, isBlacklisted, authOf, configuredProviders,
  on as onStore,
} from '../store.js';
import { Masonry, makeCard, observeImages, animateIn, siteBadge } from '../cards.js';
import { attachPullToRefresh, InfiniteLoader, loaderHTML } from '../gestures.js';
import { skeletonGrid, emptyState, errorState, inlineError, toast } from '../ui.js';
import { esc, fmtNum, debounce, store as ls } from '../util.js';
import { needsWebLogin, webLoginButton, bindWebLoginButtons, startWebLogin, needsApiKeyHelp, apiKeyHelpButton, bindApiKeyButtons } from '../bridge.js';
import { getList, setList, clearList, listKey } from '../listcache.js';

const MODES = [
  { id: 'hot', label: '热门', icon: 'flame', cap: 'HOT' },
  { id: 'new', label: '最新', icon: 'clock', cap: 'NEW' },
  { id: 'top', label: '榜单', icon: 'trophy', cap: 'TOP' },
];
const PERIODS = [
  { id: 'day', label: '今天' },
  { id: 'week', label: '本周' },
  { id: 'month', label: '本月' },
  { id: 'all', label: '全部' },
];

export const view = {
  name: 'discover',
  render(ctx) {
    const viewEl = document.getElementById('view');
    ctx.setMode('default');
    ctx.topbar({
      variant: 'brand',
      actions: [
        { icon: 'shuffle', label: '随机作品', onTap: () => openRandom() },
        { icon: 'search', label: '搜索', onTap: () => go('search', {}) },
      ],
    });

    const st = {
      mode: MODES.some((m) => m.id === ctx.params.mode) ? ctx.params.mode : 'hot',
      period: PERIODS.some((p) => p.id === ctx.params.period) ? ctx.params.period : 'week',
      site: ctx.params.site && (ctx.params.site === 'all' || state.siteMap[ctx.params.site]) ? ctx.params.site : 'all',
      page: 1,
      hasMore: true,
      loading: false,
      loaded: false,
      destroyed: false,
      masonry: null,
      loader: null,
      ptr: null,
    };

    const routeParams = () => ({
      ...(st.site === 'all' ? {} : { site: st.site }),
      ...(st.mode === 'hot' ? {} : { mode: st.mode }),
      ...(st.period === 'week' ? {} : { period: st.period }),
    });
    const cacheKey = () => listKey('discover', routeParams());
    const cached = getList(cacheKey());

    const el = document.createElement('div');
    el.className = 'page discover-page';
    el.innerHTML = `
      <section class="discover-hero">
        <div class="hero-eyebrow"><span class="live-dot"></span>聚合 ${enabledSites().length} 个站点 · 正在收听兽圈的脉搏</div>
        <h1 class="hero-title">今晚，<span class="grad-text">看点好毛</span></h1>
        <p class="hero-desc">FurAffinity、e621、Pixiv、Inkbunny 等站点的插画与小说，一次刷个够。</p>
        <div class="hero-stats">
          <div class="hero-stat"><b>${enabledSites().length}</b><span>启用站点</span></div>
          <div class="hero-stat"><b data-hero-fav>${state.favorites.length}</b><span>我的收藏</span></div>
          <div class="hero-stat"><b data-hero-hist>—</b><span>浏览历史</span></div>
        </div>
      </section>

      ${guideHTML()}

      <div class="feed-controls">
        <div class="feed-control-top">
          <div class="seg" data-seg="mode" role="tablist" aria-label="排序方式">
            <span class="seg-thumb"></span>
            ${MODES.map((m) => `<button class="seg-btn ${st.mode === m.id ? 'active' : ''}" data-mode="${m.id}" role="tab" aria-selected="${st.mode === m.id}">${icon(m.icon, 14)}${m.label}</button>`).join('')}
          </div>
          <div class="period-chips" role="group" aria-label="时间范围">
            ${PERIODS.map((p) => `<button class="period-chip ${st.period === p.id ? 'active' : ''}" data-period="${p.id}">${p.label}</button>`).join('')}
          </div>
        </div>
        <div class="chip-scroller" data-sites role="group" aria-label="站点筛选">
          <button class="chip site-chip ${st.site === 'all' ? 'active' : ''}" data-site="all">
            ${icon('layers', 14)} 全部
          </button>
          ${enabledSites().map((s) => `<button class="chip site-chip ${st.site === s.id ? 'active' : ''}" data-site="${esc(s.id)}" style="${siteStyle(s.id)}">
            <span class="site-dot"></span>${esc(s.name)}
            <span class="chip-count" data-count="${esc(s.id)}"></span>
          </button>`).join('')}
        </div>
        <div class="filter-note" data-furry hidden>${icon('shield', 12)}<span>已过滤非兽人内容</span><b data-furry-site></b></div>
      </div>

      <div class="trend-strip" data-trend></div>
      <div class="feed-area" data-feed>${skeletonGrid(6)}</div>
      <div class="feed-sentinel" data-sentinel></div>
    `;

    const feedArea = el.querySelector('[data-feed]');
    const sentinel = el.querySelector('[data-sentinel]');
    const trendEl = el.querySelector('[data-trend]');
    const footerNote = document.createElement('div');

    /* ── 首次使用引导 ─────────────────────────────────── */
    function guideNeeds() {
      const needs = [];
      const fa = state.sites.find((x) => x.id === 'furaffinity');
      if (fa && state.config.enabledSites?.includes('furaffinity') && !authOf('furaffinity').loggedIn) needs.push('fa');
      if (!configuredProviders().length) needs.push('ai');
      return needs;
    }
    function guideHTML() {
      if (ls.get('guide.dismissed', false)) return '';
      const needs = guideNeeds();
      if (!needs.length) return '';
      return `<div class="firstrun-card" data-guide>
        <div class="fr-head">${icon('sparkles', 16)}<b>首次使用引导</b><button class="fr-dismiss" data-fr-dismiss>稍后</button></div>
        <div class="fr-desc">完成下面几步，FurHub 就完整可用了</div>
        <div class="fr-actions">
          ${needs.includes('fa') ? `<button class="fr-action" data-guide-fa>
            <span class="fr-ic">${icon('shield', 19)}</span>
            <span class="grow"><b>验证 FurAffinity</b><span>通过 Cloudflare 人机验证，解锁直连</span></span>
            ${icon('chevronRight', 15)}
          </button>` : ''}
          ${needs.includes('ai') ? `<button class="fr-action" data-guide-ai>
            <span class="fr-ic">${icon('brain', 19)}</span>
            <span class="grow"><b>配置 AI 翻译</b><span>添加 AI 厂商 Key，小说可逐段翻译</span></span>
            ${icon('chevronRight', 15)}
          </button>` : ''}
        </div>
      </div>`;
    }
    function bindGuide() {
      const card = el.querySelector('[data-guide]');
      if (!card) return;
      card.querySelector('[data-fr-dismiss]')?.addEventListener('click', (e) => {
        e.stopPropagation();
        ls.set('guide.dismissed', true);
        card.style.transition = 'opacity .3s, transform .3s';
        card.style.opacity = '0';
        card.style.transform = 'translateY(-8px)';
        setTimeout(() => card.remove(), 320);
      });
      card.querySelector('[data-guide-fa]')?.addEventListener('click', () => startWebLogin('furaffinity'));
      card.querySelector('[data-guide-ai]')?.addEventListener('click', () => go('settings', { section: 'ai' }));
    }

    /* ── 随机作品 ─────────────────────────────────────── */
    async function openRandom() {
      const close = toast('正在抽一张…', { type: 'loading', duration: 0 });
      try {
        const resp = await api.random({ site: st.site === 'all' ? 'all' : st.site });
        close();
        const it = resp.item;
        if (!it?.site || !it?.id) throw new Error('没有抽到作品');
        go('post', { site: it.site, id: it.id });
      } catch (e) {
        close();
        toast(e?.message || '随机作品加载失败', { type: 'error' });
      }
    }

    /* ── 合并分站结果（按序交错，避免某站霸屏） ─────────── */
    function mergeSections(sections) {
      const lists = sections.filter((s) => s.items?.length).map((s) => [...s.items]);
      if (lists.length === 1) return lists[0];
      const out = [];
      let i = 0;
      while (lists.some((l) => i < l.length)) {
        for (const l of lists) if (i < l.length) out.push(l[i]);
        i++;
        if (out.length > 400) break;
      }
      return out;
    }

    function currentSiteSupports(modeId) {
      if (st.site === 'all') return true;
      const m = MODES.find((x) => x.id === modeId);
      return hasCap(st.site, m?.cap || 'HOT');
    }

    function refreshModeAvailability() {
      el.querySelectorAll('[data-mode]').forEach((btn) => {
        const ok = currentSiteSupports(btn.dataset.mode);
        btn.classList.toggle('disabled', !ok);
        btn.setAttribute('aria-disabled', String(!ok));
      });
    }

    function updateSegThumb() {
      const seg = el.querySelector('[data-seg="mode"]');
      const thumb = seg?.querySelector('.seg-thumb');
      const active = seg?.querySelector('.seg-btn.active');
      if (!thumb || !active) return;
      thumb.style.width = active.offsetWidth + 'px';
      thumb.style.transform = `translateX(${active.offsetLeft}px)`;
    }

    function updatePeriodUI() {
      el.querySelectorAll('[data-period]').forEach((b) => b.classList.toggle('active', b.dataset.period === st.period));
    }

    function updateSiteUI() {
      el.querySelectorAll('[data-site]').forEach((b) => b.classList.toggle('active', b.dataset.site === st.site));
      updateFurryNote();
    }

    function updateFurryNote() {
      const note = el.querySelector('[data-furry]');
      if (!note) return;
      const general = ['pixiv', 'rule34'];
      const show = state.config.furryOnly !== false && general.includes(st.site);
      note.hidden = !show;
      if (show) {
        const nameEl = note.querySelector('[data-furry-site]');
        if (nameEl) nameEl.textContent = site(st.site).name;
      }
    }

    function updateChipCounts(sections) {
      for (const sec of sections || []) {
        const target = el.querySelector(`[data-count="${CSS.escape(sec.site)}"]`);
        if (target) target.textContent = sec.total != null ? fmtNum(sec.total) : '';
      }
    }

    /* ── 趋势标签 ───────────────────────────────────────── */
    const loadTrends = debounce(async () => {
      try {
        const siteParam = st.site === 'all'
          ? (enabledSites().find((x) => hasCap(x.id, 'TAGS'))?.id || '')
          : st.site;
        const { tags } = await api.tags({ site: siteParam, q: '' });
        if (st.destroyed) return;
        const picks = (tags || []).slice(0, 12);
        if (!picks.length) { trendEl.innerHTML = ''; return; }
        trendEl.innerHTML = `<div class="trend-label">${icon('sparkles', 14)}趋势标签</div>
          <div class="chip-scroller">${picks.map((t) => `<button class="chip trend-chip" data-trend-tag="${esc(t.name)}">
            <span class="hash">#</span>${esc(t.name)}<span class="chip-count">${fmtNum(t.count)}</span>
          </button>`).join('')}</div>`;
        trendEl.querySelectorAll('[data-trend-tag]').forEach((b) => b.addEventListener('click', () => {
          go('search', { q: b.dataset.trendTag });
        }));
      } catch { if (!st.destroyed) trendEl.innerHTML = ''; }
    }, 250);

    /* ── 加载 feed ─────────────────────────────────────── */
    async function loadFeed(reset) {
      if (st.loading || st.destroyed) return;
      st.loading = true;
      const page = reset ? 1 : st.page + 1;
      if (reset) { feedArea.innerHTML = skeletonGrid(6); }
      try {
        const resp = await api.feed({ site: st.site, mode: st.mode, period: st.period, page, limit: 30 });
        if (st.destroyed) return;
        const cap = MODES.find((m) => m.id === st.mode)?.cap || 'HOT';
        const allSections = (resp.sections || []).filter((s) => s && s.site);
        // 聚合模式下，静默跳过不支持当前频道的站点（能力矩阵由后端/契约给出）
        const sections = st.site === 'all' ? allSections.filter((s) => hasCap(s.site, cap)) : allSections;
        const items = mergeSections(sections).filter((it) => !isBlacklisted(it));
        st.hasMore = sections.some((s) => s.hasMore);
        const errors = sections.filter((s) => s.error);

        if (reset) {
          feedArea.innerHTML = '';
          if (errors.length) {
            const banner = document.createElement('div');
            banner.className = 'feed-errors';
            banner.innerHTML = errors.slice(0, 2).map((s) => `<div class="feed-error-card">
              <div class="fec-main">${icon('alert-circle', 18)}
                <span><b>${esc(site(s.site).name)}</b> · ${esc(s.error)}</span>
              </div>
              <div class="fec-actions">
                ${needsApiKeyHelp(s.site, s.error) ? apiKeyHelpButton(s.site, 'btn btn-sm btn-primary') : ''}
                ${needsWebLogin(s.site, s.error) ? webLoginButton(s.site, 'btn btn-sm btn-primary') : ''}
                <button class="btn btn-sm btn-glass" data-switch="${esc(s.site)}">换站点</button>
              </div>
            </div>`).join('');
            bindWebLoginButtons(banner);
            bindApiKeyButtons(banner);
            banner.querySelectorAll('[data-switch]').forEach((b) => b.addEventListener('click', () => {
              const id = b.dataset.switch;
              if (!hasCap(id, MODES.find((m) => m.id === st.mode)?.cap)) {
                const alt = MODES.find((m) => hasCap(id, m.cap));
                if (alt) { st.mode = alt.id; syncModeUI(); }
              }
              setSite(id);
            }));
            feedArea.appendChild(banner);
          }
          if (!items.length) {
            if (errors.length) {
              feedArea.insertAdjacentHTML('beforeend', errorState({
                title: '这个频道暂时没有内容',
                desc: errors.map((e) => `${site(e.site).name}: ${e.error}`).join('；'),
                retryAction: 'retry-feed',
                extra: errors.filter((e) => needsWebLogin(e.site, e.error)).map((e) => webLoginButton(e.site, 'btn btn-glass')).join('')
                  + errors.filter((e) => needsApiKeyHelp(e.site, e.error)).map((e) => apiKeyHelpButton(e.site, 'btn btn-glass')).join(''),
              }));
              bindWebLoginButtons(feedArea);
              bindApiKeyButtons(feedArea);
            } else {
              feedArea.insertAdjacentHTML('beforeend', emptyState({
                illu: 'feed',
                title: '这里还没有作品',
                desc: '试试切换站点、排序或时间范围，或者下拉刷新看看。',
                actions: `<button class="btn btn-primary" data-action="retry-feed">${icon('refresh', 17)}重新加载</button>`,
              }));
            }
            attachRetry();
            st.hasMore = false;
            st.loaded = true;
            return;
          }
          const grid = document.createElement('div');
          grid.className = 'feed-masonry';
          feedArea.appendChild(grid);
          st.masonry = new Masonry(grid, { gap: 12, minColW: 168 });
          st.masonry.addMany(items);
          requestAnimationFrame(() => {
            observeImages(grid);
            animateIn(st.masonry.nodes, 18, 240);
          });
          st.sectionsCache = allSections;
          saveCache();
          if (!st.loader) initLoader();
        } else if (items.length && st.masonry) {
          st.masonry.addMany(items);
          requestAnimationFrame(() => { observeImages(feedArea); });
          saveCache();
        }
        st.page = page;
        st.loaded = true;
        updateChipCounts(allSections);
        if (!st.hasMore && st.loader) st.loader.markEnd();
        else if (st.hasMore) sentinel.dataset.state = '';
        loadTrends();
      } catch (e) {
        console.warn('[discover] feed failed', e);
        if (reset) {
          feedArea.innerHTML = errorState({
            title: '聚合流加载失败',
            desc: e?.message || '网络开小差了',
            retryAction: 'retry-feed',
          });
          attachRetry();
          st.hasMore = false;
        } else {
          toast(e?.message || '加载更多失败', { type: 'error' });
          st.loader?.markError();
        }
      } finally {
        st.loading = false;
      }
    }

    function saveCache() {
      if (!st.masonry) return;
      setList(cacheKey(), {
        items: st.masonry.items.slice(),
        page: st.page,
        hasMore: st.hasMore,
        sections: st.sectionsCache || [],
        savedAt: Date.now(),
      });
    }

    function renderCached() {
      const data = cached;
      if (!data?.items?.length) return false;
      feedArea.innerHTML = '';
      const grid = document.createElement('div');
      grid.className = 'feed-masonry';
      feedArea.appendChild(grid);
      st.masonry = new Masonry(grid, { gap: 12, minColW: 168 });
      st.masonry.addMany(data.items);
      st.page = data.page || 1;
      st.hasMore = !!data.hasMore;
      st.loaded = true;
      st.sectionsCache = data.sections || [];
      updateChipCounts(st.sectionsCache);
      requestAnimationFrame(() => { observeImages(grid); });
      if (st.hasMore) initLoader();
      else sentinel.innerHTML = `<span class="feed-end">— 已经到底啦 —</span>`;
      loadTrends();
      return true;
    }

    function attachRetry() {
      feedArea.querySelectorAll('[data-action="retry-feed"]').forEach((b) => b.addEventListener('click', () => {
        st.page = 1;
        st.hasMore = true;
        loadFeed(true);
      }));
    }

    function initLoader() {
      st.loader = new InfiniteLoader({
        sentinel,
        viewEl,
        load: async () => {
          await loadFeed(false);
          return st.hasMore;
        },
      });
    }

    /* ── 交互 ─────────────────────────────────────────── */
    function syncModeUI() {
      el.querySelectorAll('[data-mode]').forEach((b) => {
        const on = b.dataset.mode === st.mode;
        b.classList.toggle('active', on);
        b.setAttribute('aria-selected', String(on));
      });
      updateSegThumb();
      replaceParams({ mode: st.mode === 'hot' ? undefined : st.mode });
    }

    function setSite(id) {
      st.site = id;
      updateSiteUI();
      refreshModeAvailability();
      replaceParams({ site: id === 'all' ? undefined : id });
      st.page = 1; st.hasMore = true;
      if (st.loader) { st.loader.destroy(); st.loader = null; }
      loadFeed(true);
    }

    el.querySelectorAll('[data-mode]').forEach((b) => b.addEventListener('click', () => {
      if (st.mode === b.dataset.mode) return;
      if (!currentSiteSupports(b.dataset.mode)) {
        toast(`${site(st.site).name} 不支持该频道`, { type: 'info' });
        return;
      }
      st.mode = b.dataset.mode;
      syncModeUI();
      st.page = 1;
      if (st.loader) { st.loader.destroy(); st.loader = null; }
      loadFeed(true);
    }));

    el.querySelectorAll('[data-period]').forEach((b) => b.addEventListener('click', () => {
      if (st.period === b.dataset.period) return;
      st.period = b.dataset.period;
      updatePeriodUI();
      replaceParams({ period: st.period === 'week' ? undefined : st.period });
      st.page = 1;
      if (st.loader) { st.loader.destroy(); st.loader = null; }
      loadFeed(true);
    }));

    el.querySelectorAll('[data-site]').forEach((b) => b.addEventListener('click', () => setSite(b.dataset.site)));

    // 下拉刷新
    st.ptr = attachPullToRefresh(viewEl, async () => {
      if (st.loading) return;
      st.page = 1;
      st.hasMore = true;
      if (st.loader) { st.loader.destroy(); st.loader = null; }
      clearList(cacheKey());
      await loadFeed(true);
      if (!st.destroyed) toast('已刷新', { type: 'success', duration: 1400 });
    }, { disabled: () => st.loading });

    // hero 统计：历史数量 + 收藏数量实时更新
    api.history().then((r) => {
      if (st.destroyed) return;
      const n = (r.items || []).length;
      const heroHist = el.querySelector('[data-hero-hist]');
      if (heroHist) heroHist.textContent = fmtNum(n);
    }).catch(() => {});
    const offFav = onStore('favorites', () => {
      const heroFav = el.querySelector('[data-hero-fav]');
      if (heroFav) heroFav.textContent = fmtNum(state.favorites.length);
    });
    const offConfig = onStore('config', () => updateFurryNote());

    ctx.onCleanup(() => {
      st.destroyed = true;
      st.loader?.destroy();
      st.ptr?.destroy();
      st.masonry?.destroy();
      offFav(); offConfig();
    });

    bindGuide();
    updateFurryNote();
    refreshModeAvailability();
    requestAnimationFrame(() => { updateSegThumb(); });
    if (!renderCached()) loadFeed(true);
    return el;
  },
};
