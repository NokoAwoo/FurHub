// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/reader.js — 沉浸小说阅读器：字号/主题 / AI 逐段翻译 / 原文·译文·对照 / 缓存 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { back, go } from '../router.js';
import { state, site, updateConfig, readerPrefs, setReaderPrefs, isBlacklisted } from '../store.js';
import { siteBadge, observeImages } from '../cards.js';
import { openSheet, confirmSheet, toast, emptyState, errorState } from '../ui.js';
import { esc, fmtNum, fmtTime, clamp, store as ls, debounce } from '../util.js';

const THEMES = [
  { id: 'night', label: '墨夜', bg: '#0a0912', fg: '#d9d4e8', dim: '#9a92b5' },
  { id: 'sepia', label: '羊皮纸', bg: '#f4ead8', fg: '#3b2e1e', dim: '#7a6a52' },
  { id: 'green', label: '护眼', bg: '#dfe9dc', fg: '#25312a', dim: '#5f7064' },
  { id: 'paper', label: '白纸', bg: '#fbfbfd', fg: '#1d1b24', dim: '#6b6779' },
];
const LINE_HEIGHTS = [
  { id: 'tight', label: '紧凑', value: 1.6 },
  { id: 'normal', label: '标准', value: 1.85 },
  { id: 'loose', label: '宽松', value: 2.1 },
];
const BATCH_CHARS = 1500;
const BATCH_MAX_PARAS = 6;

export const view = {
  name: 'novel',
  render(ctx) {
    ctx.setMode('reader');
    ctx.setTabbar(false);
    const viewEl = document.getElementById('view');
    const siteId = ctx.params.site;
    const id = ctx.params.id;
    const key = `${siteId}:${id}`;
    let destroyed = false;
    let novel = null;
    let paras = [];
    let rootEl = null;
    let transCtl = null;
    let onScroll = null;
    let saveTimer = null;
    const prevTitle = document.title;

    const el = document.createElement('div');
    el.className = 'page reader-page';
    el.innerHTML = `<div class="reader-skeleton">
      <div class="skel" style="height:38vh;border-radius:0 0 28px 28px"></div>
      <div class="page-pad stack gap-12" style="padding-top:22px">
        <div class="skel" style="height:26px;width:72%"></div>
        <div class="skel" style="height:14px;width:46%"></div>
        <div class="skel skel-text" style="width:100%"></div>
        <div class="skel skel-text" style="width:96%"></div>
        <div class="skel skel-text" style="width:88%"></div>
      </div>
    </div>`;

    ctx.onCleanup(() => {
      destroyed = true;
      transCtl?.abort?.();
      if (onScroll) viewEl.removeEventListener('scroll', onScroll);
      document.title = prevTitle;
      saveProgress.flush?.();
    });

    async function loadNovel() {
      if (destroyed) return;
      if (!siteId || !id) {
        el.innerHTML = `<div class="reader-error">${errorState({ title: '小说参数缺失', desc: '请从小说列表进入阅读器' })}</div>`;
        return;
      }
      el.innerHTML = `<div class="reader-skeleton">
        <div class="skel" style="height:38vh;border-radius:0 0 28px 28px"></div>
        <div class="page-pad stack gap-12" style="padding-top:22px">
          <div class="skel" style="height:26px;width:72%"></div>
          <div class="skel" style="height:14px;width:46%"></div>
          <div class="skel skel-text" style="width:100%"></div>
          <div class="skel skel-text" style="width:96%"></div>
          <div class="skel skel-text" style="width:88%"></div>
        </div>
      </div>`;
      try {
        const resp = await api.novel({ site: siteId, id });
        if (destroyed) return;
        novel = resp.novel;
        if (!novel?.content) throw new Error('小说内容为空');
        paras = splitParagraphs(novel.content);
        render();
      } catch (e) {
        if (destroyed) return;
        el.innerHTML = `<div class="reader-error">${errorState({
          title: '小说加载失败',
          desc: e.message || '源站暂时不可用',
          retryAction: 'retry-novel',
        })}
        <div class="center mt-12"><button class="btn btn-glass" data-back-novels>${icon('back', 17)}返回小说列表</button></div></div>`;
        el.querySelector('[data-action="retry-novel"]')?.addEventListener('click', () => { loadNovel(); });
        el.querySelector('[data-back-novels]')?.addEventListener('click', () => go('novels'));
      }
    }
    loadNovel();

    function splitParagraphs(content) {
      return String(content).split(/\n\s*\n/).map((p) => p.trim()).filter(Boolean);
    }

    /* ═══════════════ 渲染 ═══════════════ */
    function render() {
      const s = site(siteId);
      const prefsTheme = readerPrefs('theme') || 'night';
      const prefsLine = readerPrefs('line') || 'normal';
      const mode = readerPrefs('mode.' + key) || 'original';
      const fontScale = clamp(Number(state.config.readerFontScale) || 1, 0.85, 1.6);
      const cover = novel.cover || '';
      const chapters = novel.chapters || [];
      const wordCount = String(novel.content).replace(/\s/g, '').length;
      const providers = state.config.aiProviders || [];
      const savedProviderId = readerPrefs('transProvider.' + key);
      const providerId = savedProviderId && providers.some((p) => p.id === savedProviderId)
        ? savedProviderId : (state.config.activeProviderId || providers[0]?.id || null);
      const cache = readCache(providerId);
      const cachedCount = cache ? cache.translations.filter(Boolean).length : 0;

      document.title = `${novel.title || '阅读'} · FurHub`;

      el.innerHTML = `
        <div class="reader" data-reader data-rtheme="${esc(prefsTheme)}" data-mode="original">
          <header class="reader-head" data-head>
            <div class="reader-head-bar">
              <button class="rd-btn" data-back aria-label="返回">${icon('back', 23)}</button>
              <div class="reader-head-title">
                <span class="rd-site" style="--sc:${s.color}"><span class="site-dot"></span>${esc(s.name)}</span>
                <b class="ellipsis">${esc(novel.title || '无题小说')}</b>
              </div>
              <button class="rd-btn" data-head-more aria-label="更多" data-more>${icon('more', 21)}</button>
            </div>
            <div class="reader-progress"><i data-progress style="width:0%"></i></div>
          </header>

          <article class="novel-article">
            <div class="novel-hero">
              ${cover ? `<div class="novel-hero-bg"><img src="${esc(cover)}" alt="" aria-hidden="true"></div>` : ''}
              <div class="novel-hero-fade"></div>
              <div class="novel-hero-inner">
                <div class="novel-kicker">
                  ${siteBadge(siteId)}
                  <span class="novel-kind">${icon('bookOpen', 12)}${chapters.length ? `${chapters.length} 章` : '短篇'}</span>
                </div>
                <h1 class="novel-title">${esc(novel.title || '无题小说')}</h1>
                <div class="novel-byline">
                  ${novel.author?.avatar ? `<img src="${esc(novel.author.avatar)}" alt="" loading="lazy">` : `<span class="novel-avatar-empty">${icon('user', 16)}</span>`}
                  <span class="grow"><b>${esc(novel.author?.name || '匿名')}</b><span class="novel-byline-sub">${fmtTime(novel.createdAt)} · ${fmtNum(wordCount)} 字</span></span>
                  ${novel.author ? `<button class="btn btn-sm btn-glass" data-artist>${icon('user', 14)}画师页</button>` : ''}
                </div>
                ${novel.tags?.length ? `<div class="novel-tags">${novel.tags.slice(0, 8).map((t) => `<button class="novel-tag" data-tag="${esc(t)}">#${esc(t)}</button>`).join('')}</div>` : ''}
                ${chapters.length ? `<div class="novel-chapter-row">${chapters.slice(0, 5).map((c, i) => `<span class="novel-chapter-chip">${String(i + 1).padStart(2, '0')} ${esc(c.title)}</span>`).join('')}</div>` : ''}
              </div>
            </div>

            <div class="novel-body" data-body>
              ${paras.map((p, i) => `<p class="para" data-i="${i}"><span class="para-orig">${esc(p)}</span><span class="para-trans" data-trans></span></p>`).join('')}
            </div>

            <div class="reader-end">
              <div class="reader-end-line"></div>
              <span>— 全文完 —</span>
              <div class="reader-end-actions">
                <button class="btn btn-glass" data-back-novels>${icon('bookOpen', 16)}返回小说列表</button>
              </div>
            </div>
          </article>

          <div class="trans-progress" data-tp hidden>
            <div class="tp-head">
              <span class="loader-ring"></span>
              <span class="grow" data-tp-text>AI 翻译中…</span>
              <button class="tp-cancel" data-tp-cancel>取消</button>
            </div>
            <div class="tp-bar"><i data-tp-bar style="width:0%"></i></div>
          </div>

          <footer class="reader-foot" data-foot>
            <div class="reader-mode-seg" data-mode-seg role="tablist" aria-label="阅读模式">
              <button class="rm-btn ${mode === 'original' ? 'active' : ''}" data-mode-btn="original" role="tab">原文</button>
              <button class="rm-btn ${mode === 'translated' ? 'active' : ''}" data-mode-btn="translated" role="tab">译文</button>
              <button class="rm-btn ${mode === 'compare' ? 'active' : ''}" data-mode-btn="compare" role="tab">对照</button>
              <span class="rm-thumb"></span>
            </div>
            <div class="reader-tools">
              <button class="rt-btn" data-toc>${icon('list', 19)}<span>目录</span></button>
              <button class="rt-btn rt-main" data-translate>
                ${icon('translate', 19)}<span>AI 翻译</span>
                ${cachedCount ? `<em class="rt-badge">${cachedCount}</em>` : ''}
              </button>
              <button class="rt-btn" data-font>${icon('type', 19)}<span>Aa</span></button>
            </div>
          </footer>
        </div>
      `;
      rootEl = el.querySelector('[data-reader]');
      rootEl.style.setProperty('--reader-scale', String(fontScale));
      rootEl.style.setProperty('--reader-lh', String(LINE_HEIGHTS.find((l) => l.id === prefsLine)?.value || 1.85));
      applyTheme(prefsTheme);
      rootEl.dataset.mode = mode;
      positionModeThumb();
      transCtl = { translations: [], running: false, aborted: false, providerId: providerId || null, abort: () => {} };
      applyTranslations(cache?.translations || []);
      if (mode !== 'original') updateModeUI(mode);

      observeImages(el);
      bind();
      initScroll();
      return el;
    }

    /* ═══════════════ 绑定 ═══════════════ */
    function bind() {
      el.querySelector('[data-back]')?.addEventListener('click', () => back());
      el.querySelectorAll('[data-back-novels]').forEach((b) => b.addEventListener('click', () => go('novels')));
      el.querySelector('[data-artist]')?.addEventListener('click', () => {
        if (novel?.author) go('artist', { site: siteId, name: novel.author.name });
      });
      el.querySelectorAll('[data-tag]').forEach((b) => b.addEventListener('click', () => go('search', { q: b.dataset.tag })));

      el.querySelector('[data-more]')?.addEventListener('click', openMoreSheet);
      el.querySelector('[data-toc]')?.addEventListener('click', openTocSheet);
      el.querySelector('[data-font]')?.addEventListener('click', openFontSheet);
      el.querySelector('[data-translate]')?.addEventListener('click', openTranslateSheet);
      el.querySelectorAll('[data-mode-btn]').forEach((b) => b.addEventListener('click', () => {
        const mode = b.dataset.modeBtn;
        const has = countTrans() > 0;
        if (mode !== 'original' && !has && !transCtl?.running) {
          toast('还没有译文，先点「AI 翻译」试试', { type: 'info' });
          return;
        }
        updateModeUI(mode);
        setReaderPrefs('mode.' + key, mode);
        positionModeThumb();
      }));
      el.querySelector('[data-tp-cancel]')?.addEventListener('click', () => cancelTranslation());
    }

    /* ═══════════════ 主题 / 字号 ═══════════════ */
    function applyTheme(themeId) {
      const theme = THEMES.find((t) => t.id === themeId) || THEMES[0];
      rootEl.dataset.rtheme = theme.id;
      rootEl.style.setProperty('--reader-bg', theme.bg);
      rootEl.style.setProperty('--reader-fg', theme.fg);
      rootEl.style.setProperty('--reader-dim', theme.dim);
    }

    function positionModeThumb() {
      const seg = el.querySelector('[data-mode-seg]');
      const thumb = seg?.querySelector('.rm-thumb');
      const active = seg?.querySelector('.rm-btn.active');
      if (!thumb || !active) return;
      thumb.style.width = active.offsetWidth + 'px';
      thumb.style.transform = `translateX(${active.offsetLeft}px)`;
    }

    function updateModeUI(mode) {
      rootEl.dataset.mode = mode;
      el.querySelectorAll('[data-mode-btn]').forEach((b) => b.classList.toggle('active', b.dataset.modeBtn === mode));
      positionModeThumb();
    }

    /* ═══════════════ 翻译缓存 / 文本 ═══════════════ */
    function cacheKey(providerId) { return `transCache.${key}.${providerId || 'none'}`; }
    function readCache(providerId) {
      if (!providerId) return null;
      return ls.get(cacheKey(providerId), null);
    }
    function writeCache(providerId) {
      if (!providerId || !transCtl) return;
      ls.set(cacheKey(providerId), { translations: transCtl.translations, providerId, updatedAt: Date.now() });
    }
    function currentProviderId() {
      const providers = state.config.aiProviders || [];
      const saved = readerPrefs('transProvider.' + key);
      if (saved && providers.some((p) => p.id === saved)) return saved;
      return state.config.activeProviderId || providers[0]?.id || null;
    }
    function countTrans() {
      return transCtl?.translations?.filter(Boolean).length || 0;
    }
    function applyTranslations(arr) {
      transCtl.translations = arr ? [...arr] : new Array(paras.length).fill('');
      el.querySelectorAll('.para').forEach((node) => {
        const i = Number(node.dataset.i);
        const t = transCtl.translations[i] || '';
        const span = node.querySelector('[data-trans]');
        if (t) {
          span.textContent = t;
          span.classList.remove('empty');
          node.classList.add('has-trans');
        } else {
          span.textContent = '';
          node.classList.remove('has-trans');
        }
      });
      updateTransBadge();
    }
    function updateTransBadge() {
      const btn = el.querySelector('[data-translate]');
      if (!btn) return;
      const n = countTrans();
      let badge = btn.querySelector('.rt-badge');
      if (n) {
        if (!badge) { badge = document.createElement('em'); badge.className = 'rt-badge'; btn.appendChild(badge); }
        badge.textContent = String(n);
      } else badge?.remove();
    }

    /* ═══════════════ AI 翻译 ═══════════════ */
    function openTranslateSheet() {
      const providers = state.config.aiProviders || [];
      const configured = providers.filter((p) => p.apiKey);
      const activeId = currentProviderId();
      const hasAny = countTrans() > 0;
      const body = document.createElement('div');
      body.className = 'trans-sheet';
      if (!providers.length) {
        body.innerHTML = `<div class="trans-empty">
          <div class="state-title">还没有配置 AI 厂商</div>
          <div class="state-desc">在设置里添加 DeepSeek / OpenAI / Claude 等兼容接口的 API Key，即可翻译小说。</div>
        </div>`;
      } else {
        body.innerHTML = `
          <div class="trans-provider-list">
            ${providers.map((p) => {
              const configured = !!p.apiKey;
              return `<button class="trans-provider ${p.id === activeId ? 'active' : ''} ${configured ? '' : 'unconfigured'}" data-provider="${esc(p.id)}" ${configured ? '' : 'aria-disabled="true"'}>
                <span class="tp-radio">${p.id === activeId ? '<i></i>' : ''}</span>
                <span class="grow">
                  <b>${esc(p.name)}</b>
                  <span class="tp-model">${esc(p.model || p.style || '')} · ${esc(p.baseUrl || '')}</span>
                </span>
                <span class="tp-state ${configured ? 'on' : 'off'}">${configured ? '已配置' : '未配置 Key'}</span>
              </button>`;
            }).join('')}
          </div>
          ${hasAny ? `<div class="trans-cache-note">${icon('checkCircle', 15)} 已缓存 ${countTrans()} / ${paras.length} 段译文，可继续翻译剩余段落。</div>` : ''}
          <div class="trans-target">
            <span class="tiny faint">目标语言</span>
            <span class="chip active">简体中文</span>
            <span class="tiny faint" style="margin-left:auto">按段落流式翻译 · 约 ${Math.ceil(paras.length / 4)} 批</span>
          </div>
          <div class="trans-hint">${icon('info', 14)} 翻译调用你自己配置的 AI 厂商，内容不会经过 FurHub 服务器。</div>
        `;
      }
      const foot = document.createElement('div');
      foot.className = 'sheet-actions';
      foot.innerHTML = `<button class="btn btn-ghost grow" data-cancel>取消</button>
        <button class="btn btn-primary grow" data-start ${configured.length ? '' : 'disabled'}>${icon('sparkles', 17)}${hasAny ? '继续翻译' : '开始翻译'}</button>`;
      const sheet = openSheet({ title: 'AI 翻译本章', sub: `${paras.length} 段 · ${esc(novel.title || '')}`, body, foot });
      let selected = activeId;
      body.querySelectorAll('[data-provider]').forEach((b) => b.addEventListener('click', () => {
        if (b.classList.contains('unconfigured')) { toast('该厂商还没有配置 API Key', { type: 'info' }); return; }
        selected = b.dataset.provider;
        body.querySelectorAll('[data-provider]').forEach((x) => { x.classList.toggle('active', x === b); x.querySelector('.tp-radio').innerHTML = x === b ? '<i></i>' : ''; });
      }));
      foot.querySelector('[data-cancel]').addEventListener('click', () => sheet.close());
      const startBtn = foot.querySelector('[data-start]');
      startBtn.addEventListener('click', () => {
        if (!selected) { toast('请选择一个 AI 厂商', { type: 'error' }); return; }
        sheet.close();
        startTranslation(selected);
      });
    }

    async function startTranslation(providerId) {
      if (transCtl?.running) { toast('正在翻译中…', { type: 'info' }); return; }
      setReaderPrefs('transProvider.' + key, providerId);
      const existingProvider = transCtl.providerId;
      if (existingProvider && existingProvider !== providerId) {
        const cache = readCache(providerId);
        applyTranslations(cache?.translations || new Array(paras.length).fill(''));
      }
      transCtl.providerId = providerId;
      transCtl.running = true;
      transCtl.aborted = false;
      const ctrl = new AbortController();
      transCtl.abort = () => ctrl.abort();
      const pending = [];
      for (let i = 0; i < paras.length; i++) if (!transCtl.translations[i]) pending.push(i);
      if (!pending.length) {
        transCtl.running = false;
        toast('本章已全部翻译完成', { type: 'success' });
        if (rootEl.dataset.mode === 'original') updateModeUI('compare');
        return;
      }
      const batches = [];
      let cur = [], chars = 0;
      for (const i of pending) {
        const len = paras[i].length;
        if (cur.length && (cur.length >= BATCH_MAX_PARAS || chars + len > BATCH_CHARS)) { batches.push(cur); cur = []; chars = 0; }
        cur.push(i); chars += len;
      }
      if (cur.length) batches.push(cur);
      transCtl.totalBatches = batches.length;
      transCtl.doneBatches = 0;
      transCtl.total = pending.length;
      transCtl.done = 0;
      showTransProgress(`AI 翻译中 0 / ${pending.length} 段`, 0);
      // 翻译模式下如果处于原文模式，先切到对照，实时看到效果
      if (rootEl.dataset.mode === 'original') updateModeUI('compare');
      setReaderPrefs('mode.' + key, rootEl.dataset.mode);
      let failed = false;
      try {
        for (let b = 0; b < batches.length; b++) {
          if (transCtl.aborted) break;
          const batch = batches[b];
          try {
            const resp = await api.translate({
              texts: batch.map((i) => paras[i]),
              target: state.config.targetLang || 'zh-CN',
              providerId,
              signal: ctrl.signal,
            });
            if (destroyed) return;
            const arr = resp.translations || [];
            batch.forEach((pi, k) => { transCtl.translations[pi] = arr[k] || ''; });
            transCtl.done += batch.length;
            applyTranslations(transCtl.translations);
            writeCache(providerId);
            showTransProgress(`AI 翻译中 ${transCtl.done} / ${pending.length} 段`, transCtl.done / pending.length);
            // 让出主线程，流式渲染
            await new Promise((r) => setTimeout(r, 60));
          } catch (e) {
            if (e?.isAbort || ctrl.signal.aborted) break;
            failed = true;
            toast(e.message || '翻译失败', { type: 'error', duration: 3000 });
            break;
          }
        }
        if (transCtl.aborted) {
          toast(`已取消，保留已翻译的 ${countTrans()} 段`, { type: 'info' });
        } else if (!failed) {
          toast(`翻译完成 · ${countTrans()} 段`, { type: 'success' });
        }
      } finally {
        transCtl.running = false;
        transCtl.abort = () => {};
        hideTransProgress();
        updateTransBadge();
      }
    }

    function cancelTranslation() {
      if (!transCtl?.running) return;
      transCtl.aborted = true;
      transCtl.abort?.();
    }

    function showTransProgress(text, ratio) {
      const tp = el.querySelector('[data-tp]');
      if (!tp) return;
      tp.hidden = false;
      tp.querySelector('[data-tp-text]').textContent = text;
      tp.querySelector('[data-tp-bar]').style.width = `${Math.round(ratio * 100)}%`;
      requestAnimationFrame(() => tp.classList.add('show'));
    }
    function hideTransProgress() {
      const tp = el.querySelector('[data-tp]');
      if (!tp) return;
      tp.classList.remove('show');
      setTimeout(() => { if (tp.isConnected) tp.hidden = true; }, 320);
    }

    /* ═══════════════ 目录 / 字体 / 更多 sheet ═══════════════ */
    function openTocSheet() {
      const chapters = novel.chapters || [];
      const body = document.createElement('div');
      body.className = 'toc-sheet';
      body.innerHTML = `
        <div class="toc-progress">
          <div class="row-between"><span class="small dim">阅读进度</span><b data-toc-pct>0%</b></div>
          <div class="toc-bar"><i data-toc-bar></i></div>
        </div>
        <div class="toc-chapters">
          ${chapters.length
            ? chapters.map((c, i) => `<button class="toc-row" data-chapter="${i}">
                <span class="toc-num">${String(i + 1).padStart(2, '0')}</span>
                <span class="grow">${esc(c.title)}</span>${icon('chevronRight', 16)}
              </button>`).join('')
            : `<div class="toc-empty">${icon('bookOpen', 20)}<span>这篇小说没有分章，全文已合并展示。</span></div>`}
        </div>
        <div class="row gap-12 mt-16">
          <button class="btn btn-glass grow" data-toc-top>${icon('arrowUp', 16)}回到开头</button>
          <button class="btn btn-glass grow" data-toc-bottom>${icon('arrowDown', 16)}跳到结尾</button>
        </div>`;
      const sheet = openSheet({ title: '目录', sub: `${chapters.length ? chapters.length + ' 章' : '全文'} · ${fmtNum(paras.length)} 段`, body });
      const pct = readProgress();
      body.querySelector('[data-toc-pct]').textContent = Math.round(pct * 100) + '%';
      body.querySelector('[data-toc-bar]').style.width = `${pct * 100}%`;
      body.querySelectorAll('[data-chapter]').forEach((b) => b.addEventListener('click', () => {
        sheet.close();
        toast('全文已合并展示，继续向下滑动即可阅读', { type: 'info', duration: 1800 });
        viewEl.scrollTo({ top: Math.min(viewEl.scrollHeight, 200), behavior: 'smooth' });
      }));
      body.querySelector('[data-toc-top]')?.addEventListener('click', () => { sheet.close(); viewEl.scrollTo({ top: 0, behavior: 'smooth' }); });
      body.querySelector('[data-toc-bottom]')?.addEventListener('click', () => { sheet.close(); viewEl.scrollTo({ top: viewEl.scrollHeight, behavior: 'smooth' }); });
    }

    function openFontSheet() {
      const body = document.createElement('div');
      body.className = 'font-sheet';
      const cur = clamp(Number(state.config.readerFontScale) || 1, 0.85, 1.6);
      const curLine = readerPrefs('line') || 'normal';
      const curTheme = readerPrefs('theme') || 'night';
      body.innerHTML = `
        <div class="font-group">
          <div class="font-label"><span>字号</span><b data-font-pct>${Math.round(cur * 100)}%</b></div>
          <div class="font-size-row">
            <button class="font-btn" data-font-dec aria-label="减小字号">A-</button>
            <input type="range" min="85" max="160" step="5" value="${Math.round(cur * 100)}" data-font-range aria-label="字号">
            <button class="font-btn big" data-font-inc aria-label="增大字号">A+</button>
          </div>
        </div>
        <div class="font-group">
          <div class="font-label"><span>行距</span></div>
          <div class="seg-line">${LINE_HEIGHTS.map((l) => `<button class="chip ${curLine === l.id ? 'active' : ''}" data-line="${l.id}">${l.label}</button>`).join('')}</div>
        </div>
        <div class="font-group">
          <div class="font-label"><span>阅读主题</span></div>
          <div class="theme-grid">
            ${THEMES.map((t) => `<button class="theme-swatch ${curTheme === t.id ? 'active' : ''}" data-theme="${t.id}" style="--sw-bg:${t.bg};--sw-fg:${t.fg}">
              <span class="sw-dot">Aa</span><span>${t.label}</span>
            </button>`).join('')}
          </div>
        </div>
        <div class="font-group">
          <button class="btn btn-ghost btn-block" data-clear-cache>${icon('trash', 16)}清除本章译文缓存</button>
        </div>`;
      const sheet = openSheet({ title: '阅读设置', body });
      const applyFont = (v) => {
        const scale = clamp(v, 0.85, 1.6);
        rootEl.style.setProperty('--reader-scale', String(scale));
        body.querySelector('[data-font-pct]').textContent = Math.round(scale * 100) + '%';
        const range = body.querySelector('[data-font-range]');
        if (range) range.value = String(Math.round(scale * 100));
        updateConfig({ readerFontScale: scale });
      };
      body.querySelector('[data-font-dec]')?.addEventListener('click', () => applyFont((Number(rootEl.style.getPropertyValue('--reader-scale')) || cur) - 0.05));
      body.querySelector('[data-font-inc]')?.addEventListener('click', () => applyFont((Number(rootEl.style.getPropertyValue('--reader-scale')) || cur) + 0.05));
      body.querySelector('[data-font-range]')?.addEventListener('input', (e) => applyFont(Number(e.target.value) / 100));
      body.querySelectorAll('[data-line]').forEach((b) => b.addEventListener('click', () => {
        readerPrefs('line');
        setReaderPrefs('line', b.dataset.line);
        rootEl.style.setProperty('--reader-lh', String(LINE_HEIGHTS.find((l) => l.id === b.dataset.line)?.value || 1.85));
        body.querySelectorAll('[data-line]').forEach((x) => x.classList.toggle('active', x === b));
      }));
      body.querySelectorAll('[data-theme]').forEach((b) => b.addEventListener('click', () => {
        setReaderPrefs('theme', b.dataset.theme);
        applyTheme(b.dataset.theme);
        body.querySelectorAll('[data-theme]').forEach((x) => x.classList.toggle('active', x === b));
      }));
      body.querySelector('[data-clear-cache]')?.addEventListener('click', async () => {
        const ok = await confirmSheet({ title: '清除译文缓存', message: '将删除本章在本机缓存的全部译文（不影响 AI 厂商配置）。', confirmText: '清除', danger: true, icon: 'trash' });
        if (!ok) return;
        const providers = state.config.aiProviders || [];
        providers.forEach((p) => ls.del(cacheKey(p.id)));
        applyTranslations(new Array(paras.length).fill(''));
        updateModeUI('original');
        sheet.close();
        toast('译文缓存已清除', { type: 'success' });
      });
    }

    function openMoreSheet() {
      openSheet({
        title: '更多',
        body: (() => {
          const body = document.createElement('div');
          body.className = 'action-list';
          const actions = [
            { icon: 'translate', label: 'AI 翻译设置', onTap: () => openTranslateSheet() },
            { icon: 'link', label: '打开原站', onTap: () => { if (novel?.url) window.open(novel.url, '_blank'); } },
            { icon: 'copy', label: '复制原文', onTap: async () => {
              try { await navigator.clipboard.writeText(paras.join('\n\n')); toast('原文已复制', { type: 'success' }); }
              catch { toast('复制失败', { type: 'error' }); }
            } },
            { icon: 'bookOpen', label: '返回小说列表', onTap: () => go('novels') },
          ];
          for (const a of actions) {
            const btn = document.createElement('button');
            btn.className = 'action-row';
            btn.innerHTML = `${icon(a.icon, 20)}<span class="grow">${esc(a.label)}</span>`;
            btn.addEventListener('click', () => { sheet.close(); a.onTap(); });
            body.appendChild(btn);
          }
          return body;
        })(),
      });
    }

    /* ═══════════════ 滚动进度 / 进度恢复 / 自动隐藏 ═══════════════ */
    const saveProgress = debounce(() => {
      const p = readProgress();
      ls.set('progress.' + key, { ratio: p, updatedAt: Date.now() });
    }, 500);
    function readProgress() {
      const max = viewEl.scrollHeight - viewEl.clientHeight;
      return max > 0 ? clamp(viewEl.scrollTop / max, 0, 1) : 0;
    }
    function initScroll() {
      const head = el.querySelector('[data-head]');
      const foot = el.querySelector('[data-foot]');
      const progressBar = el.querySelector('[data-progress]');
      let lastY = 0;
      let chromeHidden = false;
      onScroll = () => {
        const y = viewEl.scrollTop;
        const max = viewEl.scrollHeight - viewEl.clientHeight;
        const p = max > 0 ? clamp(y / max, 0, 1) : 0;
        if (progressBar) progressBar.style.width = `${(p * 100).toFixed(2)}%`;
        if (y > lastY + 10 && y > 180 && !chromeHidden) {
          chromeHidden = true;
          rootEl.classList.add('chrome-hidden');
        } else if (y < lastY - 12 && chromeHidden) {
          chromeHidden = false;
          rootEl.classList.remove('chrome-hidden');
        }
        if (y <= 4 && chromeHidden) { chromeHidden = false; rootEl.classList.remove('chrome-hidden'); }
        lastY = y;
        saveProgress();
      };
      viewEl.addEventListener('scroll', onScroll, { passive: true });
      // 恢复阅读位置
      const saved = ls.get('progress.' + key, null);
      if (saved?.ratio > 0.02) {
        requestAnimationFrame(() => {
          requestAnimationFrame(() => {
            const max = viewEl.scrollHeight - viewEl.clientHeight;
            viewEl.scrollTop = saved.ratio * max;
            if (saved.ratio > 0.05) toast(`已恢复上次阅读进度 ${Math.round(saved.ratio * 100)}%`, { type: 'info', duration: 1800 });
          });
        });
      }
      // 首次进入的底部安全区
      rootEl.classList.add('reader-ready');
    }
    return el;
  },
};
