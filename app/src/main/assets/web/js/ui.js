// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* ui.js — Toast / Sheet / 确认框 / 插图状态 / 骨架屏 / 粒子 */
import { h, esc, prefersReducedMotion, vibrate } from './util.js';
import { icon } from './icons.js';

/* ═══════════════════ Toast ═══════════════════ */
export function toast(message, { type = 'info', duration = 2400, icon: iconName } = {}) {
  const root = document.getElementById('toast-root');
  if (!root) return () => {};
  while (root.children.length >= 3) root.firstElementChild.remove();
  const ic = iconName || (type === 'success' ? 'check-circle' : type === 'error' ? 'alert-circle' : type === 'loading' ? 'spinner' : 'info');
  const node = h(`<div class="toast ${type}" role="status">
    ${icon(ic, 17)}
    <span>${esc(message)}</span>
  </div>`);
  root.appendChild(node);
  const close = () => {
    if (!node.isConnected) return;
    node.classList.add('out');
    setTimeout(() => node.remove(), 320);
  };
  if (type !== 'loading' && duration > 0) setTimeout(close, duration);
  return close;
}

/* ═══════════════════ Sheet ═══════════════════ */
let sheetSeq = 0;
/**
 * @param {{title?:string, sub?:string, body?:string|HTMLElement, foot?:string|HTMLElement, onClose?:Function, className?:string, dismissible?:boolean}} opts
 */
export function openSheet(opts = {}) {
  const { title = '', sub = '', body = '', foot = '', onClose, className = '', dismissible = true } = opts;
  const id = `sheet-${++sheetSeq}`;
  const wrap = h(`<div class="sheet-wrap" id="${id}">
    <div class="sheet-scrim"></div>
    <div class="sheet ${className}" role="dialog" aria-modal="true" aria-label="${esc(title || '面板')}">
      <div class="sheet-grabber"></div>
      ${title || sub ? `<div class="sheet-head">
        <div class="grow">
          ${title ? `<div class="sheet-title">${title}</div>` : ''}
          ${sub ? `<div class="sheet-sub">${sub}</div>` : ''}
        </div>
        <button class="tb-btn sheet-close" aria-label="关闭">${icon('close', 21)}</button>
      </div>` : ''}
      <div class="sheet-body">${typeof body === 'string' ? body : ''}</div>
      ${foot ? `<div class="sheet-foot">${typeof foot === 'string' ? foot : ''}</div>` : ''}
    </div>
  </div>`);
  const bodyEl = wrap.querySelector('.sheet-body');
  const footEl = wrap.querySelector('.sheet-foot');
  if (body instanceof HTMLElement) bodyEl.appendChild(body);
  if (foot instanceof HTMLElement) footEl?.appendChild(foot);
  document.getElementById('sheet-root').appendChild(wrap);
  requestAnimationFrame(() => requestAnimationFrame(() => wrap.classList.add('show')));

  const sheetEl = wrap.querySelector('.sheet');
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    wrap.classList.remove('show');
    setTimeout(() => { wrap.remove(); onClose?.(); }, 400);
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (e) => { if (e.key === 'Escape') close(); };
  document.addEventListener('keydown', onKey);
  if (dismissible) {
    wrap.querySelector('.sheet-scrim').addEventListener('click', close);
    wrap.querySelector('.sheet-close')?.addEventListener('click', close);
    // 下拉手势关闭
    let startY = 0, dy = 0, dragging = false;
    const onDown = (e) => {
      if (e.target.closest('button, a, input, textarea, select')) return;
      dragging = true; startY = e.touches ? e.touches[0].clientY : e.clientY; dy = 0;
      sheetEl.style.transition = 'none';
    };
    const onMove = (e) => {
      if (!dragging) return;
      const y = e.touches ? e.touches[0].clientY : e.clientY;
      dy = Math.max(0, y - startY);
      sheetEl.style.transform = `translate3d(0,${dy}px,0)`;
      if (dy > 4) e.preventDefault?.();
    };
    const onUp = () => {
      if (!dragging) return;
      dragging = false;
      sheetEl.style.transition = '';
      sheetEl.style.transform = '';
      if (dy > 110) close();
    };
    const head = wrap.querySelector('.sheet-head, .sheet-grabber');
    head?.addEventListener('touchstart', onDown, { passive: true });
    head?.addEventListener('touchmove', onMove, { passive: false });
    head?.addEventListener('touchend', onUp);
    head?.addEventListener('mousedown', onDown);
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  }
  // 让 body 里的 foot 元素可用
  requestAnimationFrame(() => {
    wrap.querySelectorAll('[data-sheet-foot]').forEach((n) => footEl?.appendChild(n));
  });
  return { el: wrap, sheet: sheetEl, body: bodyEl, foot: footEl, close };
}

/** 确认框 */
export function confirmSheet({ title = '确认操作', message = '', confirmText = '确认', cancelText = '取消', danger = false, icon: ic = 'alert-circle' }) {
  return new Promise((resolve) => {
    let done = false;
    const finish = (v) => { if (done) return; done = true; resolve(v); sheet.close(); };
    const body = h(`<div class="confirm-body">
      <div class="confirm-icon ${danger ? 'danger' : ''}">${icon(ic, 26)}</div>
      <div class="confirm-text">${message}</div>
    </div>`);
    const foot = h(`<div class="sheet-actions">
      <button class="btn btn-ghost grow" data-cancel>${esc(cancelText)}</button>
      <button class="btn ${danger ? 'btn-danger' : 'btn-primary'} grow" data-ok>${esc(confirmText)}</button>
    </div>`);
    foot.querySelector('[data-cancel]').addEventListener('click', () => finish(false));
    foot.querySelector('[data-ok]').addEventListener('click', () => { vibrate(10); finish(true); });
    const sheet = openSheet({ title, body, foot, onClose: () => finish(false) });
  });
}

/** 动作面板 */
export function actionSheet({ title = '更多操作', actions = [] }) {
  const body = h(`<div class="action-list"></div>`);
  for (const a of actions) {
    if (!a) continue;
    const btn = h(`<button class="action-row ${a.danger ? 'danger' : ''}">
      ${icon(a.icon || 'chevronRight', 20)}
      <span class="grow">${esc(a.label)}</span>
      ${a.hint ? `<span class="faint tiny">${esc(a.hint)}</span>` : ''}
    </button>`);
    btn.addEventListener('click', async () => {
      sheet.close();
      await a.onTap?.();
    });
    body.appendChild(btn);
  }
  const sheet = openSheet({ title, body });
  return sheet;
}

/* ═══════════════════ 状态插图（纯 SVG / CSS） ═══════════════════ */
let artSeq = 0;
function artWrap(inner, { float = true } = {}) {
  const id = 'art' + (++artSeq);
  return `<div class="state-art">
    <svg viewBox="0 0 160 140" fill="none" xmlns="http://www.w3.org/2000/svg" aria-hidden="true">
      <defs>
        <linearGradient id="${id}a" x1="0" y1="140" x2="160" y2="0">
          <stop stop-color="#22d3ee"/><stop offset=".5" stop-color="#a78bfa"/><stop offset="1" stop-color="#f472b6"/>
        </linearGradient>
        <linearGradient id="${id}b" x1="0" y1="0" x2="160" y2="140">
          <stop stop-color="#fbbf24"/><stop offset="1" stop-color="#e879f9"/>
        </linearGradient>
        <radialGradient id="${id}g" cx=".5" cy=".5" r=".5">
          <stop stop-color="#a78bfa" stop-opacity=".42"/><stop offset="1" stop-color="#a78bfa" stop-opacity="0"/>
        </radialGradient>
      </defs>
      <ellipse cx="80" cy="112" rx="52" ry="12" fill="url(#${id}g)"/>
      <g class="${float ? 'float' : ''}">${inner.replaceAll('{a}', `url(#${id}a)`).replaceAll('{b}', `url(#${id}b)`).replaceAll('{s}', `url(#${id}a)`)}</g>
    </svg>
  </div>`;
}

const ART = {
  search: `<circle cx="72" cy="66" r="30" fill="rgba(255,255,255,.04)" stroke="{s}" stroke-width="2.6"/>
    <path d="m94 89 20 20" stroke="{s}" stroke-width="4" stroke-linecap="round"/>
    <path d="M60 66a12 12 0 0 1 12-12" stroke="{b}" stroke-width="3" stroke-linecap="round" opacity=".9"/>
    <circle cx="45" cy="34" r="2" fill="{b}"/><circle cx="120" cy="42" r="2.4" fill="{a}"/><circle cx="128" cy="88" r="1.6" fill="{b}"/><circle cx="32" cy="92" r="1.6" fill="{a}"/>`,
  feed: `<g stroke="{s}" stroke-width="2.4" fill="none">
      <ellipse cx="80" cy="82" rx="24" ry="19" fill="rgba(255,255,255,.04)"/>
      <ellipse cx="61" cy="54" rx="8.5" ry="10" fill="rgba(255,255,255,.04)"/>
      <ellipse cx="79" cy="46" rx="8.5" ry="11" fill="rgba(255,255,255,.04)"/>
      <ellipse cx="97" cy="49" rx="8.5" ry="10.5" fill="rgba(255,255,255,.04)"/>
      <ellipse cx="110" cy="64" rx="7.5" ry="9" fill="rgba(255,255,255,.04)"/>
      <circle cx="80" cy="82" r="43" stroke-dasharray="2 8" opacity=".5"/>
      <circle cx="80" cy="82" r="55" stroke="{b}" stroke-dasharray="1 12" opacity=".45"/>
    </g>
    <circle cx="123" cy="38" r="2.4" fill="{b}"/><circle cx="34" cy="42" r="1.8" fill="{a}"/><circle cx="28" cy="84" r="2" fill="{b}"/>`,
  error: `<g stroke="{a}" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round">
      <circle cx="80" cy="66" r="26" fill="rgba(255,255,255,.03)"/>
      <path d="M80 54v16M80 80h.01" stroke-width="4"/>
      <path d="M48 100c8-10 18-12 26-6M112 100c-8-10-18-12-26-6" opacity=".55"/>
      <path d="M116 38l12-8M124 52h13M110 26l4-12" stroke="{b}" opacity=".8"/>
    </g><circle cx="40" cy="36" r="2" fill="{b}"/><circle cx="132" cy="86" r="2.4" fill="{a}"/>`,
  offline: `<g stroke="{s}" stroke-width="2.6" stroke-linecap="round" fill="none">
      <path d="M48 96a17 17 0 0 1 3-33.7A25 25 0 0 1 99 56a16 16 0 0 1 13 15.5A15 15 0 0 1 110 96H48z" fill="rgba(255,255,255,.04)"/>
      <path d="M34 34l92 84" stroke="{b}" stroke-width="3.4"/>
    </g><circle cx="124" cy="36" r="2" fill="{b}"/>`,
  auth: `<g stroke="{s}" stroke-width="2.6" fill="none" stroke-linecap="round">
      <rect x="58" y="62" width="44" height="38" rx="9" fill="rgba(255,255,255,.04)"/>
      <path d="M68 62V52a12 12 0 0 1 24 0v10"/>
      <circle cx="80" cy="79" r="3.4" fill="{b}" stroke="none"/>
      <path d="M80 82v8" stroke-width="2.4"/>
    </g><path d="M119 40l6-10M124 52h11M41 44h-9" stroke="{b}" stroke-width="2" stroke-linecap="round" opacity=".8"/>`,
  favorites: `<path d="M80 98s-33-19-33-43a17.5 17.5 0 0 1 33-7.4A17.5 17.5 0 0 1 113 55c0 24-33 43-33 43z" fill="rgba(255,255,255,.04)" stroke="{s}" stroke-width="2.6" stroke-linejoin="round"/>
    <path d="M99 30l3.4 8.2 8.2 3.4-8.2 3.4L99 53l-3.4-8-8.2-3.4 8.2-3.4z" fill="{b}" opacity=".85"/>
    <circle cx="38" cy="36" r="2" fill="{b}"/>`,
  history: `<g stroke="{s}" stroke-width="2.6" fill="none" stroke-linecap="round">
      <circle cx="80" cy="68" r="28" fill="rgba(255,255,255,.04)"/>
      <path d="M80 53v16l11 7"/><path d="M52 68a28 28 0 1 1 8 20"/>
      <path d="M52 44v14h13" stroke="{b}"/>
    </g>`,
  blacklist: `<g stroke="{s}" stroke-width="2.5" fill="none" stroke-linecap="round">
      <path d="M80 36l30 11v20c0 18-12 30-30 36-18-6-30-18-30-36V47z" fill="rgba(255,255,255,.04)"/>
      <path d="M66 66l28 28M94 66 66 94" stroke="{b}" stroke-width="3.2"/>
    </g>`,
  novels: `<g stroke="{s}" stroke-width="2.5" fill="rgba(255,255,255,.04)" stroke-linejoin="round">
      <path d="M80 54c-8-7-20-10-31-9v46c11-1 23 2 31 9 8-7 20-10 31-9V45c-11-1-23 2-31 9z"/>
      <path d="M80 54v46" fill="none"/>
      <path d="M58 62c6 0 11 1 15 3M58 74c6 0 11 1 15 3M102 62c-6 0-11 1-15 3" fill="none" opacity=".6"/>
    </g><path d="M80 26l2.4 6 6 2.4-6 2.4-2.4 6-2.4-6-6-2.4 6-2.4z" fill="{b}" opacity=".9"/>`,
  translate: `<g stroke="{s}" stroke-width="2.5" fill="none" stroke-linecap="round" stroke-linejoin="round">
      <path d="M40 44h34M57 36v8c0 14-8 24-17 29"/>
      <path d="M47 58c2 10 10 18 21 21"/>
      <path d="M78 100l16-34 16 34M84 88h20" stroke="{b}"/>
    </g>`,
  star: `<path d="M80 34l8 17 19 3-14 13 4 19-17-9-17 9 4-19-14-13 19-3z" fill="rgba(255,255,255,.04)" stroke="{s}" stroke-width="2.6" stroke-linejoin="round"/>
    <circle cx="122" cy="40" r="2.4" fill="{b}"/><circle cx="36" cy="52" r="2" fill="{a}"/>`,
};

export function illustration(kind = 'feed') {
  return artWrap(ART[kind] || ART.feed);
}

export function emptyState({ illu = 'feed', title = '这里空空如也', desc = '', actions = '' } = {}) {
  return `<div class="state-block">
    ${illustration(illu)}
    <div class="state-title">${esc(title)}</div>
    ${desc ? `<div class="state-desc">${esc(desc)}</div>` : ''}
    ${actions ? `<div class="state-actions">${actions}</div>` : ''}
  </div>`;
}

export function errorState({ title = '加载失败', desc = '网络开小差了，请稍后重试', retryLabel = '重新加载', retryAction = 'retry', extra = '' } = {}) {
  return `<div class="state-block">
    ${illustration('error')}
    <div class="state-title">${esc(title)}</div>
    <div class="state-desc">${esc(desc)}</div>
    <div class="state-actions">
      <button class="btn btn-primary" data-action="${esc(retryAction)}">${icon('refresh', 17)}${esc(retryLabel)}</button>
      ${extra}
    </div>
  </div>`;
}

export function inlineError(message, { retryAction = '', retryLabel = '重试' } = {}) {
  return `<div class="inline-error">${icon('alert-circle', 18)}
    <span class="grow">${esc(message)}</span>
    ${retryAction ? `<button class="btn btn-sm btn-glass" data-action="${esc(retryAction)}">${esc(retryLabel)}</button>` : ''}
  </div>`;
}

/* ═══════════════════ 骨架屏 ═══════════════════ */
export function skeletonCard(widthRatio = 1.34) {
  return `<div class="skel-card">
    <div class="skel skel-media" style="aspect-ratio:1/${widthRatio}"></div>
    <div class="skel-body">
      <div class="skel skel-text" style="width:86%"></div>
      <div class="skel skel-text" style="width:54%;height:10px"></div>
      <div class="skel skel-text" style="width:38%;height:9px"></div>
    </div>
  </div>`;
}
export function skeletonGrid(count = 6) {
  return `<div class="masonry-grid">${Array.from({ length: count }, (_, i) => skeletonCard(i % 2 ? 1.45 : 1.2)).join('')}</div>`;
}
export function skeletonRows(count = 4) {
  return `<div class="skel-list">${Array.from({ length: count }, () => `
    <div class="skel-row">
      <div class="skel" style="width:58px;height:58px;border-radius:14px;flex:0 0 58px"></div>
      <div class="grow stack gap-8">
        <div class="skel skel-text" style="width:70%"></div>
        <div class="skel skel-text" style="width:44%;height:10px"></div>
      </div>
    </div>`).join('')}</div>`;
}
export function skeletonDetail() {
  return `<div class="detail-skeleton">
    <div class="skel" style="height:52vh;border-radius:0 0 26px 26px"></div>
    <div class="page-pad" style="margin-top:-20px;position:relative">
      <div class="glass glass-panel stack gap-12">
        <div class="skel skel-text" style="width:66%;height:20px"></div>
        <div class="row gap-12">
          <div class="skel skel-circle" style="width:38px;height:38px"></div>
          <div class="grow stack gap-6"><div class="skel skel-text" style="width:40%"></div><div class="skel skel-text" style="width:24%;height:9px"></div></div>
        </div>
        <div class="skel skel-text" style="width:100%;height:11px"></div>
        <div class="skel skel-text" style="width:82%;height:11px"></div>
      </div>
    </div>
  </div>`;
}

/* ═══════════════════ 粒子 / 心跳 ═══════════════════ */
export function burstAt(el, { count = 10, color = '#f472b6', kind = 'heart', spread = 64 } = {}) {
  if (prefersReducedMotion() || !el) return;
  const rect = el.getBoundingClientRect();
  const cx = rect.left + rect.width / 2;
  const cy = rect.top + rect.height / 2;
  const root = document.getElementById('fx-root');
  if (!root) return;
  const glyphs = kind === 'heart' ? ['♥', '✦', '♥', '·'] : kind === 'star' ? ['✦', '✧', '·', '★'] : ['✦', '·', '✧'];
  for (let i = 0; i < count; i++) {
    const s = document.createElement('span');
    s.className = 'fx-particle';
    s.textContent = glyphs[i % glyphs.length];
    s.style.color = i % 3 === 0 ? color : i % 3 === 1 ? '#fbbf24' : '#22d3ee';
    s.style.left = cx + 'px';
    s.style.top = cy + 'px';
    s.style.fontSize = (10 + Math.random() * 10).toFixed(1) + 'px';
    root.appendChild(s);
    const angle = -Math.PI / 2 + (Math.random() - 0.5) * Math.PI * 1.5;
    const dist = spread * (0.5 + Math.random());
    const dx = Math.cos(angle) * dist;
    const dy = Math.sin(angle) * dist;
    const anim = s.animate([
      { transform: 'translate(-50%,-50%) scale(.4) rotate(0deg)', opacity: 0 },
      { transform: `translate(calc(-50% + ${dx * 0.55}px), calc(-50% + ${dy * 0.55}px)) scale(1.15) rotate(${(Math.random() - 0.5) * 90}deg)`, opacity: 1, offset: 0.45 },
      { transform: `translate(calc(-50% + ${dx}px), calc(-50% + ${dy}px)) scale(.5) rotate(${(Math.random() - 0.5) * 160}deg)`, opacity: 0 },
    ], { duration: 700 + Math.random() * 500, easing: 'cubic-bezier(.2,.8,.3,1)', fill: 'forwards' });
    anim.onfinish = () => s.remove();
  }
}

export function heartbeat(el) {
  if (!el || prefersReducedMotion()) return;
  el.animate([
    { transform: 'scale(1)' }, { transform: 'scale(1.28)', offset: 0.3 },
    { transform: 'scale(.94)', offset: 0.55 }, { transform: 'scale(1.12)', offset: 0.75 }, { transform: 'scale(1)' },
  ], { duration: 620, easing: 'cubic-bezier(.22,1,.36,1)' });
}

/* ═══════════════════ 启动屏 ═══════════════════ */
export function bootScreen() {
  const node = h(`<div class="boot-screen" id="boot-screen">
    <span class="boot-glow"></span>
    <span class="boot-orbit"></span>
    <div class="boot-logo-wrap">
      <div class="boot-logo"><img class="brand-icon" src="img/app-icon.png" alt="" onerror="this.remove()"><span class="brand-fb">F</span></div>
    </div>
    <div class="stack center gap-8 boot-title-wrap">
      <div class="boot-name grad-text">FurHub</div>
      <div class="boot-hint">兽圈聚合画廊</div>
    </div>
    <div class="boot-bar"><i></i></div>
    <div class="boot-sub">正在连接本地服务…</div>
  </div>`);
  document.body.appendChild(node);
  return {
    done() {
      node.classList.add('boot-leave');
      setTimeout(() => { node.classList.add('done'); setTimeout(() => node.remove(), 500); }, 380);
    },
    fail(message) {
      node.classList.remove('boot-leave');
      node.innerHTML = `<span class="boot-glow"></span>
      <div class="stack center gap-12 page-pad" style="text-align:center;position:relative;z-index:1">
        <div class="boot-logo" style="animation:none">${icon('cloudOff', 40)}</div>
        <div class="boot-name" style="font-size:20px">无法连接到 FurHub 服务</div>
        <div class="state-desc">${esc(message || '请确认本地服务已启动后重试')}</div>
        <button class="btn btn-primary" id="boot-retry">${icon('refresh', 17)}重新连接</button>
      </div>`;
      node.querySelector('#boot-retry')?.addEventListener('click', () => location.reload());
    },
  };
}

/* ═══════════════════ 保存状态徽标 ═══════════════════ */
export function flashSaved(el) {
  if (!el) return;
  el.textContent = '已保存';
  el.classList.add('show');
  clearTimeout(el._t);
  el._t = setTimeout(() => el.classList.remove('show'), 1400);
}

/* ═══════════════════ 渐进显示文本（阅读器/翻译用） ═══════════════════ */
export function fadeIn(node, cls = 'fade-in') {
  if (!node) return;
  node.classList.add(cls);
  requestAnimationFrame(() => node.classList.add('in'));
}
