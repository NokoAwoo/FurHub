// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* cards.js — 瀑布流布局 / 作品卡片 / 懒加载图片队列 / 头像兜底 */
import { icon } from './icons.js';
import { navAttr } from './router.js';
import { state, site, siteStyle, cardImage, shouldBlur, isBlacklisted } from './store.js';
import { esc, clamp, fmtNum, canHover, prefersReducedMotion, debounce, stripHtml, hueFrom } from './util.js';

/* ═══════════════ 图片并发队列（≤6） ═══════════════ */
const MAX_PARALLEL = 4;
let activeLoads = 0;
const loadQueue = [];
let isScrolling = false;
let scrollIdleTimer = 0;
function enqueueLoad(task) {
  loadQueue.push(task);
  pumpLoads();
}
function pumpLoads() {
  if (isScrolling) return; // 滚动中暂缓图片解码，滚动停下后继续
  while (activeLoads < MAX_PARALLEL && loadQueue.length) {
    const task = loadQueue.shift();
    activeLoads++;
    Promise.resolve()
      .then(task)
      .catch(() => {})
      .finally(() => { activeLoads--; pumpLoads(); });
  }
}

/* ═══════════════ 懒加载 ═══════════════ */
let io = null;
export function initLazyImages(root = document.getElementById('view')) {
  if (io) return;
  // 滚动节流门控：滚动中暂停图片请求/解码，空闲后继续
  root?.addEventListener('scroll', () => {
    isScrolling = true;
    clearTimeout(scrollIdleTimer);
    scrollIdleTimer = setTimeout(() => { isScrolling = false; pumpLoads(); }, 160);
  }, { passive: true });
  io = new IntersectionObserver((entries) => {
    for (const entry of entries) {
      if (!entry.isIntersecting) continue;
      const img = entry.target;
      io.unobserve(img);
      enqueueLoad(() => loadImg(img));
    }
  }, { root, rootMargin: '420px 0px', threshold: 0.01 });
}
export function observeImages(root = document) {
  root.querySelectorAll('img.lazy[data-src]:not([data-obs])').forEach((img) => {
    img.dataset.obs = '1';
    io?.observe(img);
  });
}
function loadImg(img) {
  return new Promise((resolve) => {
    const src = img.dataset.src;
    if (!src || !img.isConnected) { resolve(); return; }
    const done = () => resolve();
    img.addEventListener('load', () => {
      img.classList.add('loaded');
      img.closest('.media')?.classList.add('img-ready');
      done();
    }, { once: true });
    img.addEventListener('error', () => {
      img.classList.add('loaded');
      const media = img.closest('.media');
      if (media && !media.querySelector('.media-fail')) {
        media.insertAdjacentHTML('beforeend', `<div class="media-fail">${icon('image', 24)}</div>`);
      }
      done();
    }, { once: true });
    img.src = src;
  });
}
/** 直接可见图片（详情首图等） */
export function imgTag(src, alt = '', cls = '', { width, height, eager = true } = {}) {
  return `<img src="${esc(src)}" alt="${esc(alt)}" class="${cls}" ${width ? `width="${width}"` : ''} ${height ? `height="${height}"` : ''} loading="${eager ? 'eager' : 'lazy'}" decoding="async">`;
}

/* ═══════════════ 头像兜底（渐变首字母 / 站点色，不再用黑爪） ═══════════════ */
export function avatarTile(author, siteId = '', { cls = 'avatar-tile', lazy = false, size = '' } = {}) {
  const a = author || {};
  if (a.avatar) {
    return `<span class="${cls}"><img ${lazy ? `class="lazy" data-src="${esc(a.avatar)}"` : `src="${esc(a.avatar)}"`} alt="" loading="lazy" decoding="async" fetchpriority="low" onerror="this.remove()"><span class="avatar-fb" aria-hidden="true">${initialOf(a.name)}</span></span>`;
  }
  const s = siteId ? site(siteId) : null;
  const h1 = s ? s.color : `hsl(${hueFrom(a.name || siteId || 'x')} 72% 58%)`;
  return `<span class="${cls} avatar-initial" style="--av-a:${esc(h1)};--av-b:${esc(siteId ? s.color : h1)};${size ? `width:${size}px;height:${size}px;` : ''}" aria-hidden="true">${initialOf(a.name)}</span>`;
}
function initialOf(name) {
  const str = String(name || '?').trim();
  const m = str.match(/[A-Za-z0-9\u4e00-\u9fff\u3040-\u30ff]/);
  return (m ? m[0] : '?').toUpperCase();
}

/* ═══════════════ 徽标 ═══════════════ */
export function siteBadge(siteId, cls = '') {
  const s = site(siteId);
  return `<span class="site-badge ${cls}" style="--sc:${s.color}"><span class="site-dot"></span>${esc(s.name)}</span>`;
}
export function ratingChip(rating) {
  if (!rating) return '';
  const label = rating === 'safe' ? 'SFW' : rating === 'questionable' ? 'Q' : 'NSFW';
  return `<span class="rating-chip ${rating}">${label}</span>`;
}
export function countLabel(n, label) {
  return `<span class="meta-mini">${esc(fmtNum(n))} ${esc(label)}</span>`;
}
export const statOrDash = (v) => (v === null || v === undefined ? '—' : fmtNum(v));

/* ═══════════════ 卡片 ═══════════════ */
export function cardMarkup(item, opts = {}) {
  if (!item) return '';
  const s = site(item.site);
  const img = cardImage(item);
  const w = Number(item.width) || 4, h = Number(item.height) || 5;
  const ratio = clamp(w / h, 0.6, 1.75);
  const blurred = shouldBlur(item.rating);
  const isStory = item.kind === 'story';
  const isVideo = item.kind === 'video';
  const title = item.title || (isStory ? '无题小说' : '无题作品');
  const author = item.author?.name || '未知作者';
  const pages = Number(item.pageCount) || 1;
  const nav = opts.nav || navAttr('post', { site: item.site, id: item.id });
  const badgeExtra = opts.badgeExtra || opts.badge || '';
  // 点赞量：score / favCount 均可能为 null → 显示「—」而不是 0
  const likeVal = item.favCount ?? item.score;
  return `<a class="card ${isStory ? 'card-story' : ''} ${isVideo ? 'card-video' : ''} ${blurred ? 'is-nsfw-blurred' : ''}" ${nav} style="--sc:${s.color}" aria-label="${esc(title)}">
    <div class="card-media media" style="aspect-ratio:${ratio.toFixed(3)}">
      <span class="media-skel skel"></span>
      <img class="lazy" data-src="${esc(img)}" alt="${esc(title)}" width="${w}" height="${h}" loading="lazy" decoding="async" fetchpriority="low">
      <span class="card-glow"></span>
      <span class="card-top">
        ${siteBadge(item.site)}
        ${ratingChip(item.rating)}
      </span>
      <span class="card-corner">
        ${pages > 1 ? `<span class="corner-pill">${icon('layers', 11)}${pages}</span>` : ''}
        ${isStory ? `<span class="corner-pill story">${icon('bookOpen', 11)}小说</span>` : ''}
        ${isVideo ? `<span class="corner-pill video">${icon('play', 11)}视频</span>` : ''}
      </span>
      ${blurred ? `<button class="nsfw-veil" data-nsfw-reveal aria-label="显示敏感内容"><span class="nsfw-lock">${icon('lock', 18)}<em>NSFW · 点击查看</em></span></button>` : ''}
      ${badgeExtra}
    </div>
    <div class="card-body">
      <div class="card-title clamp-2">${esc(title)}</div>
      ${isStory && item.excerpt ? `<div class="card-excerpt clamp-2">${esc(stripHtml(item.excerpt))}</div>` : ''}
      <div class="card-meta">
        <span class="card-author">
          ${avatarTile(item.author, item.site, { cls: 'card-avatar', lazy: true })}
          <span class="ellipsis">${esc(author)}</span>
        </span>
        <span class="card-stats">
          <span class="meta-mini">${icon('heart', 11)}${statOrDash(likeVal)}</span>
          ${item.commentCount != null ? `<span class="meta-mini">${icon('message', 11)}${fmtNum(item.commentCount)}</span>` : ''}
        </span>
      </div>
    </div>
  </a>`;
}

export function makeCard(item, opts = {}) {
  const wrap = document.createElement('div');
  wrap.innerHTML = cardMarkup(item, opts);
  const card = wrap.firstElementChild;
  if (!card) return null;
  attachCardBehavior(card);
  return card;
}

function attachCardBehavior(card) {
  card.querySelector('[data-nsfw-reveal]')?.addEventListener('click', (e) => {
    e.preventDefault();
    e.stopPropagation();
    card.classList.remove('is-nsfw-blurred');
    card.querySelector('.nsfw-veil')?.remove();
  });
  if (!canHover() || prefersReducedMotion()) return;
  let raf = 0;
  card.addEventListener('pointermove', (e) => {
    if (e.pointerType !== 'mouse') return;
    const r = card.getBoundingClientRect();
    const px = (e.clientX - r.left) / r.width;
    const py = (e.clientY - r.top) / r.height;
    cancelAnimationFrame(raf);
    raf = requestAnimationFrame(() => {
      card.style.setProperty('--ry', ((px - 0.5) * 9).toFixed(2) + 'deg');
      card.style.setProperty('--rx', ((0.5 - py) * 8).toFixed(2) + 'deg');
      card.style.setProperty('--mx', (px * 100).toFixed(1) + '%');
      card.style.setProperty('--my', (py * 100).toFixed(1) + '%');
    });
  });
  card.addEventListener('pointerleave', () => {
    cancelAnimationFrame(raf);
    card.style.setProperty('--ry', '0deg');
    card.style.setProperty('--rx', '0deg');
  });
}

/* ═══════════════ 瀑布流（批量 append，减少 layout thrash） ═══════════════ */
export class Masonry {
  constructor(container, { gap = 12, minColW = 172, maxCols = 4, maxNodes = 240 } = {}) {
    this.el = container;
    this.gap = gap;
    this.minColW = minColW;
    this.maxCols = maxCols;
    this.cols = 2;
    this.ratioMap = new WeakMap();
    this.items = [];
    this.nodes = [];
    this.tracks = [];
    this.heights = [];
    this.maxNodes = maxNodes;
    this.nodeMeta = new WeakMap(); // node -> { col, est }
    this.el.classList.add('masonry');
    this._createTracks();
    this._ro = new ResizeObserver(debounce(() => this.relayout(), 160));
    this._ro.observe(this.el);
  }
  _colCount(width) {
    if (!width) return 2;
    return clamp(Math.floor(width / this.minColW), 2, this.maxCols);
  }
  _createTracks() {
    const width = this.el.clientWidth || 360;
    const next = this._colCount(width);
    if (next === this.tracks.length && this.tracks.length) return;
    this.cols = next;
    this.el.textContent = '';
    this.tracks = Array.from({ length: this.cols }, () => {
      const col = document.createElement('div');
      col.className = 'masonry-col';
      this.el.appendChild(col);
      return col;
    });
    this.heights = new Array(this.cols).fill(0);
  }
  _shortest() {
    let idx = 0;
    for (let i = 1; i < this.heights.length; i++) if (this.heights[i] < this.heights[idx]) idx = i;
    return idx;
  }
  _colWidth() {
    return (this.el.clientWidth - this.gap * (this.cols - 1)) / this.cols;
  }
  _estimate(node, ratio) {
    const mediaH = this._colWidth() / (ratio || 0.8);
    const bodyH = node.classList.contains('card-story') ? 112 : 92;
    return mediaH + bodyH + this.gap;
  }
  add(item, preRendered) {
    const node = preRendered || makeCard(item);
    if (!node) return null;
    const ratio = this.ratioMap.get(node) || clamp((Number(item?.width) || 4) / (Number(item?.height) || 5), 0.6, 1.75);
    this.ratioMap.set(node, ratio);
    const idx = this._shortest();
    this.tracks[idx].appendChild(node);
    this.heights[idx] += this._estimate(node, ratio);
    this.nodes.push(node);
    this.items.push(item);
    return node;
  }
  /** 批量：按最短列分组后用 DocumentFragment 一次性插入，减少重排次数 */
  addMany(list, renderFn) {
    const colFrags = this.tracks.map(() => document.createDocumentFragment());
    const addedNodes = [];
    const addedItems = [];
    for (const item of list) {
      if (!item) continue;
      if (!renderFn && isBlacklisted(item)) continue;
      const node = renderFn ? renderFn(item) : makeCard(item);
      if (!node) continue;
      const ratio = clamp((Number(item.width) || 4) / (Number(item.height) || 5), 0.6, 1.75);
      this.ratioMap.set(node, ratio);
      const idx = this._shortest();
      const est = this._estimate(node, ratio);
      this.heights[idx] += est;
      this.nodeMeta.set(node, { col: idx, est });
      colFrags[idx].appendChild(node);
      addedNodes.push(node);
      addedItems.push(item);
    }
    colFrags.forEach((frag, idx) => { if (frag.childNodes.length) this.tracks[idx].appendChild(frag); });
    this.nodes.push(...addedNodes);
    this.items.push(...addedItems);
    this._recycle();
    return addedNodes;
  }

  /** 长时间无限滚动：限制 DOM 卡片数，回收顶部离屏卡片（依赖浏览器 scroll anchoring 保持位置） */
  _recycle() {
    if (!this.maxNodes || this.nodes.length <= this.maxNodes) return;
    const view = document.getElementById('view');
    const viewTop = view ? view.getBoundingClientRect().top : 0;
    let removed = 0;
    // 批量 append（聚合流一页最多 200+ 张）时也要一次回收到位，否则 DOM 会持续超标
    while (this.nodes.length > this.maxNodes) {
      const node = this.nodes[0];
      const rect = node.getBoundingClientRect();
      if (rect.bottom > viewTop + 120) break; // 只回收视口上方足够远的卡片，避免影响正在看的内容
      const meta = this.nodeMeta.get(node);
      if (meta && this.heights[meta.col] != null) this.heights[meta.col] = Math.max(0, this.heights[meta.col] - meta.est);
      node.remove();
      this.nodes.shift();
      this.items.shift();
      removed++;
      if (removed > 600) break; // 安全阀
    }
  }
  relayout() {
    const next = this._colCount(this.el.clientWidth || 360);
    if (next === this.cols && this.tracks.length === next) return;
    const nodes = [...this.nodes];
    const items = [...this.items];
    const ratios = nodes.map((n) => this.ratioMap.get(n) || 0.8);
    this.cols = next;
    this.el.textContent = '';
    this.tracks = Array.from({ length: this.cols }, () => {
      const col = document.createElement('div');
      col.className = 'masonry-col';
      this.el.appendChild(col);
      return col;
    });
    this.heights = new Array(this.cols).fill(0);
    this.nodes = [];
    this.items = [];
    nodes.forEach((node, i) => {
      const idx = this._shortest();
      this.tracks[idx].appendChild(node);
      this.heights[idx] += this._estimate(node, ratios[i]);
      this.nodes.push(node);
      this.items.push(items[i]);
    });
  }
  clear() {
    this.el.textContent = '';
    this.tracks = Array.from({ length: this.cols }, () => {
      const col = document.createElement('div');
      col.className = 'masonry-col';
      this.el.appendChild(col);
      return col;
    });
    this.heights = new Array(this.cols).fill(0);
    this.nodes = [];
    this.items = [];
  }
  get count() { return this.nodes.length; }
  destroy() { this._ro?.disconnect(); }
}

export function animateIn(nodes, step = 22, max = 260) {
  if (prefersReducedMotion()) return;
  nodes.forEach((n, i) => {
    n.style.animation = `card-in .42s var(--ease) both`;
    n.style.animationDelay = Math.min(i * step, max) + 'ms';
  });
}
