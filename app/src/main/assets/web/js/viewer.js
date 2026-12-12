// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* viewer.js — 全屏图片查看器：缩放/翻页/下滑退出/高清原图/保存 */
import { icon } from './icons.js';
import { esc, clamp, vibrate } from './util.js';
import { native } from './bridge.js';
import { toast } from './ui.js';

const refUrl = (ref, q) => (ref && (ref[q] || ref.sample || ref.full || ref.thumbnail)) || '';

/**
 * @param {{images:Array, index?:number, title?:string, siteId?:string, itemId?:string}} opts
 */
export function openViewer({ images = [], index = 0, title = '', siteId = '', itemId = '' } = {}) {
  if (!images.length) return null;
  const total = images.length;
  let cur = clamp(index, 0, total - 1);
  const loaded = new Map();

  const root = document.createElement('div');
  root.className = 'viewer';
  root.setAttribute('role', 'dialog');
  root.setAttribute('aria-modal', 'true');
  root.setAttribute('aria-label', '全屏查看图片');
  root.innerHTML = `
    <div class="viewer-bg" aria-hidden="true"></div>
    <div class="viewer-top">
      <button class="viewer-btn" data-close aria-label="关闭">${icon('close', 22)}</button>
      <div class="viewer-title ellipsis">${esc(title || '查看图片')}</div>
      <button class="viewer-btn" data-save aria-label="保存原图">${icon('download', 20)}</button>
    </div>
    <div class="viewer-track" data-track>
      ${images.map((img, i) => `<div class="viewer-page" data-page="${i}">
        <div class="viewer-zoom" data-zoom="${i}">
          <span class="viewer-spinner"><span class="loader-ring"></span></span>
          <img class="viewer-img" alt="" draggable="false" decoding="async">
        </div>
        <div class="viewer-error" hidden>
          ${icon('cloudOff', 28)}
          <span>图片加载失败</span>
          <button class="viewer-retry" data-retry="${i}">${icon('refresh', 15)}重试</button>
        </div>
      </div>`).join('')}
    </div>
    <div class="viewer-hud">
      <span class="viewer-counter"><b data-counter>${cur + 1}</b> / ${total}</span>
      <span class="viewer-zoom-hint">${icon('zoomIn', 13)}双击/双指缩放 · 下滑退出</span>
    </div>
  `;
  document.body.appendChild(root);
  requestAnimationFrame(() => requestAnimationFrame(() => root.classList.add('show')));

  const track = root.querySelector('[data-track]');
  const counterEl = root.querySelector('[data-counter]');
  const pages = [...root.querySelectorAll('.viewer-page')];

  /* ── 图片加载：sample 先显示，full 预加载后替换 ── */
  function pageEl(i) { return pages[i]; }
  function loadPage(i) {
    if (i < 0 || i >= total) return;
    const page = pageEl(i);
    const img = page.querySelector('.viewer-img');
    const spinner = page.querySelector('.viewer-spinner');
    const errorEl = page.querySelector('.viewer-error');
    const ref = images[i] || {};
    if (loaded.get(i) === 'done') return;
    errorEl.hidden = true;
    if (!img.src) {
      const sample = refUrl(ref, 'sample');
      if (sample) img.src = sample;
    }
    const full = refUrl(ref, 'full') || ref.full;
    if (!full) { showError(i); return; }
    const pre = new Image();
    pre.decoding = 'async';
    pre.onload = () => {
      if (!root.isConnected) return;
      img.src = full;
      loaded.set(i, 'done');
      spinner.classList.add('hidden');
      page.classList.add('img-ready');
    };
    pre.onerror = () => { showError(i); };
    pre.src = full;
    // sample 加载完先撤 spinner
    img.addEventListener('load', () => spinner.classList.add('hidden'), { once: true });
  }
  function showError(i) {
    const page = pageEl(i);
    page.querySelector('.viewer-spinner')?.classList.add('hidden');
    page.querySelector('.viewer-error')?.removeAttribute('hidden');
  }

  /* ── 翻页 ── */
  function setIndex(i) {
    cur = clamp(i, 0, total - 1);
    if (counterEl) counterEl.textContent = String(cur + 1);
    loadPage(cur); loadPage(cur - 1); loadPage(cur + 1);
    resetZoom();
  }
  let scrollRaf = 0;
  function onScroll() {
    cancelAnimationFrame(scrollRaf);
    scrollRaf = requestAnimationFrame(() => {
      const i = clamp(Math.round(track.scrollLeft / Math.max(1, track.clientWidth)), 0, total - 1);
      if (i !== cur) setIndex(i);
    });
  }
  track.addEventListener('scroll', onScroll, { passive: true });

  /* ── 缩放 / 下滑关闭 ── */
  const zoom = { scale: 1, tx: 0, ty: 0, layer: null, page: -1 };
  let pinchStart = null, panStart = null, downPoint = null;
  let lastTap = 0, closeDrag = null;
  const dist = (a, b) => Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY);
  const mid = (a, b) => ({ x: (a.clientX + b.clientX) / 2, y: (a.clientY + b.clientY) / 2 });

  function layerOf(i) { return pages[i]?.querySelector('[data-zoom]'); }
  function applyZoom() {
    const layer = zoom.layer || layerOf(cur);
    if (!layer) return;
    layer.style.transform = `translate3d(${zoom.tx}px,${zoom.ty}px,0) scale(${zoom.scale})`;
    root.classList.toggle('zoomed', zoom.scale > 1.02);
  }
  function resetZoom() {
    const layer = layerOf(cur);
    if (layer) { layer.style.transform = ''; layer.style.transformOrigin = ''; layer.style.transition = ''; }
    zoom.scale = 1; zoom.tx = 0; zoom.ty = 0; zoom.layer = null;
    root.classList.remove('zoomed');
  }

  function onTouchStart(e) {
    if (e.touches.length === 2) {
      const [a, b] = e.touches;
      pinchStart = { d: dist(a, b), m: mid(a, b), scale: zoom.scale, tx: zoom.tx, ty: zoom.ty };
      zoom.layer = layerOf(cur);
      closeDrag = null;
    } else if (e.touches.length === 1) {
      const t = e.touches[0];
      downPoint = { x: t.clientX, y: t.clientY, t: Date.now() };
      if (zoom.scale > 1.02) panStart = { x: t.clientX, y: t.clientY, tx: zoom.tx, ty: zoom.ty };
      else closeDrag = { y: t.clientY, dy: 0, moved: 0 };
    }
  }
  function onTouchMove(e) {
    if (pinchStart && e.touches.length === 2) {
      e.preventDefault();
      const [a, b] = e.touches;
      const m = mid(a, b);
      const ratio = dist(a, b) / Math.max(1, pinchStart.d);
      zoom.scale = clamp(pinchStart.scale * ratio, 1, 5);
      zoom.tx = pinchStart.tx + (m.x - pinchStart.m.x);
      zoom.ty = pinchStart.ty + (m.y - pinchStart.m.y);
      applyZoom();
      return;
    }
    if (panStart && e.touches.length === 1) {
      e.preventDefault();
      const t = e.touches[0];
      zoom.tx = panStart.tx + (t.clientX - panStart.x);
      zoom.ty = panStart.ty + (t.clientY - panStart.y);
      applyZoom();
      return;
    }
    if (closeDrag && e.touches.length === 1 && zoom.scale <= 1.02) {
      const t = e.touches[0];
      const dy = t.clientY - closeDrag.y;
      const dx = Math.abs(t.clientX - downPoint.x);
      if (dy > 8 && dy > dx) {
        e.preventDefault();
        closeDrag.dy = dy;
        closeDrag.moved = dy;
        const layer = layerOf(cur);
        if (layer) {
          layer.style.transition = 'none';
          layer.style.transform = `translate3d(0,${dy}px,0) scale(${Math.max(0.82, 1 - dy / 1400)})`;
          root.style.setProperty('--drag-fade', String(clamp(1 - dy / 520, 0.25, 1)));
        }
      }
    }
  }
  function onTouchEnd(e) {
    if (e.touches.length === 0) {
      if (pinchStart) {
        pinchStart = null;
        if (zoom.scale < 1.12) { resetZoom(); }
      }
      if (panStart) { panStart = null; clampPan(); }
      if (closeDrag && closeDrag.dy > 0) {
        const layer = layerOf(cur);
        if (layer) { layer.style.transition = ''; layer.style.transform = ''; }
        root.style.removeProperty('--drag-fade');
        if (closeDrag.dy > 120) { close(); closeDrag = null; return; }
        closeDrag = null;
      }
      // 双击缩放
      if (downPoint && (!closeDrag || closeDrag.moved < 6)) {
        const now = Date.now();
        const moved = Math.abs((e.changedTouches?.[0]?.clientX ?? downPoint.x) - downPoint.x)
          + Math.abs((e.changedTouches?.[0]?.clientY ?? downPoint.y) - downPoint.y);
        if (now - lastTap < 300 && moved < 24) {
          lastTap = 0;
          toggleDoubleTap(e.changedTouches?.[0] || { clientX: downPoint.x, clientY: downPoint.y });
        } else lastTap = now;
      }
      downPoint = null;
    }
  }
  function clampPan() {
    const layer = layerOf(cur);
    if (!layer) return;
    const rect = layer.getBoundingClientRect();
    const maxX = (zoom.scale - 1) * rect.width / 2;
    const maxY = (zoom.scale - 1) * rect.height / 2;
    zoom.tx = clamp(zoom.tx, -maxX, maxX);
    zoom.ty = clamp(zoom.ty, -maxY, maxY);
    applyZoom();
  }
  function toggleDoubleTap(t) {
    if (zoom.scale > 1.05) { resetZoom(); return; }
    const layer = layerOf(cur);
    if (!layer) return;
    const rect = layer.getBoundingClientRect();
    const ox = clamp(((t.clientX - rect.left) / rect.width) * 100, 8, 92);
    const oy = clamp(((t.clientY - rect.top) / rect.height) * 100, 8, 92);
    zoom.layer = layer;
    layer.style.transformOrigin = `${ox}% ${oy}%`;
    zoom.scale = 2.6; zoom.tx = 0; zoom.ty = 0;
    applyZoom();
    vibrate(8);
  }
  track.addEventListener('touchstart', onTouchStart, { passive: true });
  track.addEventListener('touchmove', onTouchMove, { passive: false });
  track.addEventListener('touchend', onTouchEnd, { passive: true });
  track.addEventListener('touchcancel', onTouchEnd, { passive: true });

  /* ── 关闭 / 保存 ── */
  let closed = false;
  function close() {
    if (closed) return;
    closed = true;
    root.classList.remove('show');
    setTimeout(() => root.remove(), 260);
    document.removeEventListener('keydown', onKey);
  }
  function onKey(e) {
    if (e.key === 'Escape') close();
    if (e.key === 'ArrowLeft') track.scrollBy({ left: -track.clientWidth, behavior: 'smooth' });
    if (e.key === 'ArrowRight') track.scrollBy({ left: track.clientWidth, behavior: 'smooth' });
  }
  document.addEventListener('keydown', onKey);
  root.querySelector('[data-close]')?.addEventListener('click', close);
  root.querySelector('.viewer-bg')?.addEventListener('click', close);
  root.querySelectorAll('[data-retry]').forEach((b) => b.addEventListener('click', () => {
    const i = Number(b.dataset.retry);
    loaded.delete(i);
    pageEl(i).querySelector('.viewer-img').src = '';
    loadPage(i);
  }));
  root.querySelector('[data-save]')?.addEventListener('click', async () => {
    const ref = images[cur] || {};
    const url = refUrl(ref, 'full') || ref.full;
    if (!url) { toast('没有可下载的图片', { type: 'error' }); return; }
    const filename = `${siteId || 'furhub'}-${itemId || cur + 1}.jpg`;
    if (native.saveImage(url, filename)) { toast('已保存到相册 Pictures/FurHub', { type: 'success' }); return; }
    try {
      const res = await fetch(url);
      const blob = await res.blob();
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = filename;
      document.body.appendChild(a); a.click(); a.remove();
      setTimeout(() => URL.revokeObjectURL(a.href), 3000);
      toast('原图已保存', { type: 'success' });
    } catch { toast('保存失败，已打开原图', { type: 'error' }); window.open(url, '_blank'); }
  });

  // 初始滚动到位
  requestAnimationFrame(() => {
    track.scrollLeft = cur * track.clientWidth;
    setIndex(cur);
  });
  return { close };
}
