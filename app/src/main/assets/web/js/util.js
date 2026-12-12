// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* util.js — DOM / 格式化 / 本地存储 / 小工具 */

export const $ = (sel, root = document) => root.querySelector(sel);
export const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];

/** 极简 HTML 模板 → 元素（首个子节点） */
export function h(html) {
  const t = document.createElement('template');
  t.innerHTML = html.trim();
  return t.content.firstElementChild;
}
export function frag(html) {
  const t = document.createElement('template');
  t.innerHTML = html.trim();
  return t.content;
}
/** escape HTML */
export const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

export const clamp = (v, a, b) => Math.max(a, Math.min(b, v));

export function debounce(fn, wait = 200) {
  let t;
  const wrapped = (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), wait); };
  wrapped.cancel = () => clearTimeout(t);
  wrapped.flush = (...a) => { clearTimeout(t); fn(...a); };
  return wrapped;
}
export function throttle(fn, wait = 120) {
  let last = 0, timer, lastArgs;
  return (...a) => {
    const now = performance.now();
    lastArgs = a;
    if (now - last >= wait) { last = now; fn(...a); }
    else if (!timer) { timer = setTimeout(() => { timer = null; last = performance.now(); fn(...lastArgs); }, wait - (now - last)); }
  };
}
export const raf = (fn) => requestAnimationFrame(fn);
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export const nextFrame = () => new Promise((r) => requestAnimationFrame(() => r()));

/** 数字：1234 → 1.2k */
export function fmtNum(n) {
  if (n == null || Number.isNaN(n)) return '0';
  const v = Number(n);
  if (Math.abs(v) < 1000) return String(v);
  if (Math.abs(v) < 1e6) return (v / 1000).toFixed(v < 1e4 ? 1 : 0).replace(/\.0$/, '') + 'k';
  return (v / 1e6).toFixed(1).replace(/\.0$/, '') + 'M';
}
/** epoch millis → 相对时间 */
export function fmtTime(ms) {
  if (!ms) return '';
  const d = Date.now() - ms;
  if (d < 0) return '刚刚';
  if (d < 60e3) return '刚刚';
  if (d < 3600e3) return `${Math.floor(d / 60e3)} 分钟前`;
  if (d < 86400e3) return `${Math.floor(d / 3600e3)} 小时前`;
  if (d < 7 * 86400e3) return `${Math.floor(d / 86400e3)} 天前`;
  const dt = new Date(ms);
  const y = dt.getFullYear() === new Date().getFullYear() ? '' : `${dt.getFullYear()} 年 `;
  return `${y}${dt.getMonth() + 1} 月 ${dt.getDate()} 日`;
}
export function fmtDate(ms) {
  if (!ms) return '';
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}
/** 今日 / 昨日 / 更早 分组标签 */
export function dayGroup(ms) {
  if (!ms) return '更早';
  const d = new Date(ms); const now = new Date();
  const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  if (ms >= startToday) return '今天';
  if (ms >= startToday - 86400e3) return '昨天';
  if (ms >= startToday - 7 * 86400e3) return '本周';
  return '更早';
}

/** localStorage 命名空间封装（异常安全） */
export const store = {
  get(key, fallback = null) {
    try { const raw = localStorage.getItem('furhub.' + key); return raw == null ? fallback : JSON.parse(raw); }
    catch { return fallback; }
  },
  set(key, v) {
    try { localStorage.setItem('furhub.' + key, JSON.stringify(v)); return true; } catch { return false; }
  },
  del(key) { try { localStorage.removeItem('furhub.' + key); } catch { /* noop */ } },
  keys(prefix = '') {
    const out = [];
    try {
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (k && k.startsWith('furhub.' + prefix)) out.push(k.slice(7));
      }
    } catch { /* noop */ }
    return out;
  },
  clearNamespace() {
    try {
      const rm = [];
      for (let i = 0; i < localStorage.length; i++) { const k = localStorage.key(i); if (k && k.startsWith('furhub.')) rm.push(k); }
      rm.forEach((k) => localStorage.removeItem(k));
      return rm.length;
    } catch { return 0; }
  },
};

export const vibrate = (pattern = 8) => { try { if (typeof window !== 'undefined' && window.__fhVibrate) { window.__fhVibrate(pattern); return; } } catch { /* noop */ } try { navigator.vibrate?.(pattern); } catch { /* noop */ } };
export const prefersReducedMotion = () => { try { return matchMedia('(prefers-reduced-motion: reduce)').matches; } catch { return false; } };
export const canHover = () => { try { return matchMedia('(hover: hover) and (pointer: fine)').matches; } catch { return false; } };

/** 颜色：hex → rgba */
export function hexA(hex, a = 1) {
  const m = /^#?([a-f\d]{2})([a-f\d]{2})([a-f\d]{2})$/i.exec(String(hex || '').trim());
  if (!m) return `rgba(34,211,238,${a})`;
  return `rgba(${parseInt(m[1], 16)},${parseInt(m[2], 16)},${parseInt(m[3], 16)},${a})`;
}
export function isLightColor(hex) {
  const m = /^#?([a-f\d]{2})([a-f\d]{2})([a-f\d]{2})$/i.exec(String(hex || '').trim());
  if (!m) return false;
  const [r, g, b] = [parseInt(m[1], 16), parseInt(m[2], 16), parseInt(m[3], 16)];
  return (r * 0.299 + g * 0.587 + b * 0.114) > 150;
}

/** 简单 hash（配色用） */
export function hashStr(s) {
  let h = 2166136261;
  for (let i = 0; i < String(s).length; i++) { h ^= String(s).charCodeAt(i); h = Math.imul(h, 16777619); }
  return h >>> 0;
}
export function hueFrom(str) { return hashStr(str) % 360; }

/** HTML/实体 → 纯文本（摘要类字段用） */
export function stripHtml(raw) {
  if (raw == null) return '';
  const str = String(raw);
  if (!/[<&]/.test(str)) return str;
  let doc;
  try { doc = new DOMParser().parseFromString(str, 'text/html'); } catch { return str.replace(/<[^>]*>/g, ''); }
  return (doc.body.textContent || '').replace(/\s+/g, ' ').trim();
}

/** 净化 descriptionHtml：只留安全标签，链接 target=_blank */
export function sanitizeHtml(raw) {
  if (!raw) return '';
  const ALLOW = new Set(['P', 'BR', 'B', 'STRONG', 'I', 'EM', 'A', 'UL', 'OL', 'LI', 'BLOCKQUOTE', 'CODE', 'SPAN', 'DIV', 'H1', 'H2', 'H3', 'H4', 'HR']);
  let doc;
  try { doc = new DOMParser().parseFromString(String(raw), 'text/html'); } catch { return ''; }
  const walk = (node) => {
    for (const child of [...node.childNodes]) {
      if (child.nodeType === 3) continue;
      if (child.nodeType !== 1) { child.remove(); continue; }
      if (!ALLOW.has(child.tagName)) {
        // 保留文字内容
        const text = document.createTextNode(child.textContent || '');
        child.replaceWith(text);
        continue;
      }
      for (const attr of [...child.attributes]) {
        const n = attr.name.toLowerCase();
        if (n.startsWith('on') || n === 'style' || n === 'src' || n === 'srcset') child.removeAttribute(attr.name);
        if (n !== 'href' && n !== 'title') child.removeAttribute(attr.name);
      }
      if (child.tagName === 'A') {
        if (!/^https?:/i.test(child.getAttribute('href') || '')) child.removeAttribute('href');
        child.setAttribute('target', '_blank');
        child.setAttribute('rel', 'noopener noreferrer');
      }
      walk(child);
    }
  };
  walk(doc.body);
  return doc.body.innerHTML;
}

/** 元素带涟漪 */
export function bindRipple(root = document) {
  root.addEventListener('pointerdown', (e) => {
    const target = e.target.closest('.chip, .btn, .tab, .drawer-item, .ripple');
    if (!target || target.disabled) return;
    if (prefersReducedMotion()) return;
    const rect = target.getBoundingClientRect();
    const ink = document.createElement('span');
    ink.className = 'ripple-ink';
    const size = Math.max(rect.width, rect.height) * 1.9;
    ink.style.width = ink.style.height = size + 'px';
    ink.style.left = (e.clientX - rect.left - size / 2) + 'px';
    ink.style.top = (e.clientY - rect.top - size / 2) + 'px';
    target.appendChild(ink);
    setTimeout(() => ink.remove(), 650);
  }, { passive: true });
}

/** 进入视口时的延迟渐入（用于 stagger） */
export function stagger(nodes, step = 26, max = 300) {
  nodes.forEach((n, i) => { n.style.animationDelay = Math.min(i * step, max) + 'ms'; });
}

export function truncate(s, n = 100) {
  s = String(s ?? '');
  return s.length > n ? s.slice(0, n - 1) + '…' : s;
}

/** 简易 UUID */
export function uid(prefix = 'id') {
  return `${prefix}-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 7)}`;
}

/** 事件委托 */
export function on(root, type, selector, handler, opts) {
  const fn = (e) => {
    const t = e.target.closest(selector);
    if (t && root.contains(t)) handler(e, t);
  };
  root.addEventListener(type, fn, opts);
  return () => root.removeEventListener(type, fn, opts);
}
