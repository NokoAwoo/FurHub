// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* gestures.js — 下拉刷新 / 无限滚动 */
import { icon } from './icons.js';
import { clamp, prefersReducedMotion } from './util.js';

/* ═══════════════ 下拉刷新 ═══════════════ */
export function attachPullToRefresh(viewEl, onRefresh, { threshold = 58, disabled = () => false } = {}) {
  const ptr = document.createElement('div');
  ptr.className = 'ptr';
  ptr.innerHTML = `${icon('refresh', 19)}<span class="sr-only">下拉刷新</span>`;
  document.body.appendChild(ptr);

  let startY = 0;
  let pulling = false;
  let active = false;
  let distance = 0;
  let refreshing = false;

  const setVisual = (d) => {
    const p = clamp(d / (threshold * 1.7), 0, 1);
    ptr.style.transform = `translate3d(-50%, ${(-52 + p * 58).toFixed(1)}px, 0) scale(${(0.6 + p * 0.4).toFixed(2)})`;
    ptr.style.opacity = String(clamp(p * 1.6, 0, 1));
    ptr.style.setProperty('--rot', `${Math.round(p * 240)}deg`);
    ptr.classList.toggle('visible', d > 2);
  };
  const reset = () => {
    ptr.classList.remove('spinning', 'visible');
    ptr.style.transform = '';
    ptr.style.opacity = '0';
    ptr.style.setProperty('--rot', '0deg');
  };

  const onStart = (e) => {
    if (refreshing || disabled() || e.touches.length !== 1) return;
    if (viewEl.scrollTop > 0) return;
    startY = e.touches[0].clientY;
    pulling = true;
    active = false;
    distance = 0;
  };
  const onMove = (e) => {
    if (!pulling || refreshing) return;
    const dy = e.touches[0].clientY - startY;
    if (dy <= 0) { if (active) reset(); active = false; return; }
    if (viewEl.scrollTop > 0) { pulling = false; reset(); return; }
    // 阻尼曲线
    distance = Math.min(110, dy * 0.52);
    if (distance > 4) {
      active = true;
      if (e.cancelable) e.preventDefault();
      setVisual(distance);
    }
  };
  const onEnd = async () => {
    if (!pulling) return;
    pulling = false;
    if (!active || refreshing) { reset(); return; }
    active = false;
    if (distance >= threshold && typeof onRefresh === 'function') {
      refreshing = true;
      ptr.classList.add('visible', 'spinning');
      ptr.style.transform = 'translate3d(-50%, 6px, 0) scale(1)';
      ptr.style.opacity = '1';
      try { await onRefresh(); } catch (e) { console.warn('[ptr] refresh failed', e); }
      refreshing = false;
      reset();
    } else {
      reset();
    }
  };
  viewEl.addEventListener('touchstart', onStart, { passive: true });
  viewEl.addEventListener('touchmove', onMove, { passive: false });
  viewEl.addEventListener('touchend', onEnd);
  viewEl.addEventListener('touchcancel', onEnd);

  return {
    destroy() {
      viewEl.removeEventListener('touchstart', onStart);
      viewEl.removeEventListener('touchmove', onMove);
      viewEl.removeEventListener('touchend', onEnd);
      viewEl.removeEventListener('touchcancel', onEnd);
      ptr.remove();
    },
    get refreshing() { return refreshing; },
  };
}

/* ═══════════════ 无限滚动 ═══════════════ */
export class InfiniteLoader {
  /**
   * @param {{root?:HTMLElement, sentinel:HTMLElement, load:()=>Promise<boolean|void>, onLoading?:Function}} opts
   */
  constructor({ sentinel, viewEl = document.getElementById('view'), load, rootMargin = '640px 0px' }) {
    this.sentinel = sentinel;
    this.load = load;
    this.loading = false;
    this.ended = false;
    this.failed = false;
    this.io = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting)) this.trigger();
    }, { root: viewEl, rootMargin });
    this.io.observe(sentinel);
  }
  async trigger() {
    if (this.loading || this.ended || this.failed) return;
    // 连续滚动时延后翻页请求与 DOM append，等滚动空闲再加载
    if (document.body.classList.contains('is-scrolling')) {
      this.sentinel.dataset.state = '';
      clearTimeout(this._deferTimer);
      this._deferTimer = setTimeout(() => this.trigger(), 220);
      return;
    }
    this.loading = true;
    this.sentinel.dataset.state = 'loading';
    try {
      const more = await this.load();
      if (more === false) this.markEnd();
    } catch (e) {
      this.failed = true;
      this.sentinel.dataset.state = 'error';
      this.sentinel.innerHTML = `<button class="btn btn-sm btn-glass" data-retry>${icon('refresh', 15)}加载失败，点击重试</button>`;
      this.sentinel.querySelector('[data-retry]')?.addEventListener('click', () => {
        this.failed = false;
        this.trigger();
      });
    } finally {
      this.loading = false;
      if (!this.ended && !this.failed) this.sentinel.dataset.state = '';
    }
  }
  markEnd() {
    this.ended = true;
    this.sentinel.dataset.state = 'end';
    this.sentinel.innerHTML = `<span class="feed-end">— 已经到底啦 —</span>`;
    this.io?.disconnect();
  }
  markError() { this.failed = true; }
  destroy() { this.io?.disconnect(); }
}

export function loaderHTML() {
  return `<div class="feed-loader"><span class="loader-ring"></span><span>加载更多…</span></div>`;
}
