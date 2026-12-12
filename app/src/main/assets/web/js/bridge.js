// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* bridge.js — Android 原生桥（window.FurHubNative）能力检测与降级 */
import { toast } from './ui.js';
import { icon } from './icons.js';
import { api } from './api.js';
import { setAuthStatus, refreshAuthStatus, refreshConfig, markAuthFresh } from './store.js';

export const WEB_LOGIN = {
  furaffinity: { url: 'https://www.furaffinity.net/', label: 'FurAffinity 网页验证', hint: '通过 Cloudflare 人机验证，登录后自动保存 Cookie' },
  pixiv: { url: 'https://www.pixiv.net/', label: 'Pixiv 网页登录', hint: '登录后导入 PHPSESSID，可解锁 R18 与关注流' },
  sofurry: { url: 'https://www.sofurry.com/', label: 'SoFurry 网页登录', hint: '登录后自动保存 Cookie，解锁关注流与完整内容' },
};

/** 各站点 API Key 获取入口（错误文案含 API Key 时给引导按钮） */
const API_KEY_HELP = {
  rule34: { url: 'https://rule34.xxx/index.php?page=account&s=options', label: '去获取 API Key' },
};

export function needsApiKeyHelp(siteId, error) {
  if (!API_KEY_HELP[siteId]) return false;
  return /api\s*key|api_key|missing authentication|user_id/i.test(String(error || ''));
}

export function apiKeyHelpButton(siteId, cls = 'btn btn-sm btn-primary') {
  const cfg = API_KEY_HELP[siteId];
  if (!cfg) return '';
  return `<button class="${cls}" data-api-key-help="${siteId}">${icon('key', 15)}${cfg.label}</button>`;
}

export function bindApiKeyButtons(root = document) {
  root.querySelectorAll('[data-api-key-help]').forEach((b) => {
    if (b.dataset.bound) return;
    b.dataset.bound = '1';
    b.addEventListener('click', (e) => {
      e.preventDefault();
      e.stopPropagation();
      const cfg = API_KEY_HELP[b.dataset.apiKeyHelp];
      if (!cfg) return;
      native.openExternal(cfg.url);
    });
  });
}

export const native = {
  get available() {
    try { return !!window.FurHubNative; } catch { return false; }
  },
  version() {
    try { return window.FurHubNative?.version?.() || null; } catch { return null; }
  },
  webLogin(siteId) {
    const cfg = WEB_LOGIN[siteId];
    if (!cfg) return false;
    try {
      if (window.FurHubNative?.webLogin) {
        window.FurHubNative.webLogin(siteId, cfg.url, cfg.label);
        return true;
      }
    } catch (e) { console.warn('[bridge] webLogin failed', e); }
    return false;
  },
  /** 保存图片到系统相册（APK 原生实现）；返回是否已交给原生处理 */
  saveImage(url, filename) {
    try {
      if (window.FurHubNative?.saveImage && url) {
        window.FurHubNative.saveImage(url, filename || '');
        return true;
      }
    } catch (e) { console.warn('[bridge] saveImage failed', e); }
    return false;
  },
  openExternal(url) {
    try {
      if (window.FurHubNative?.openExternal) { window.FurHubNative.openExternal(url); return; }
    } catch { /* fallthrough */ }
    window.open(url, '_blank', 'noopener');
  },
  vibrate(ms = 8) {
    try {
      if (window.FurHubNative?.vibrate) { window.FurHubNative.vibrate(ms); return; }
    } catch { /* noop */ }
    try { navigator.vibrate?.(ms); } catch { /* noop */ }
  },
  toast(text) {
    try { if (window.FurHubNative?.toast) { window.FurHubNative.toast(text); return; } } catch { /* noop */ }
    toast(text);
  },
};

/** 是否需要在列表里给出「去网页验证」入口 */
export function needsWebLogin(siteId, error) {
  if (!siteId || !WEB_LOGIN[siteId]) return false;
  if (siteId === 'furaffinity') return true; // FA 的错误通常就是 Cloudflare 验证
  return /验证|verify|challenge|cloudflare|login|登录/i.test(String(error || ''));
}

export function webLoginButton(siteId, cls = 'btn btn-sm btn-glass') {
  const cfg = WEB_LOGIN[siteId];
  if (!cfg) return '';
  return `<button class="${cls}" data-web-login="${siteId}">去网页验证</button>`;
}

/** 触发网页验证，浏览器环境优雅提示 */
export function startWebLogin(siteId) {
  const cfg = WEB_LOGIN[siteId];
  if (!cfg) return;
  if (native.webLogin(siteId)) return;
  toast('网页验证需在 APK 内使用；浏览器开发环境请手动在设置粘贴 Cookie', { type: 'info', duration: 3200 });
}

/** 绑定页面内所有的 [data-web-login] 按钮 */
export function bindWebLoginButtons(root = document) {
  root.querySelectorAll('[data-web-login]').forEach((b) => {
    if (b.dataset.bound) return;
    b.dataset.bound = '1';
    b.addEventListener('click', (e) => {
      e.preventDefault();
      e.stopPropagation();
      startWebLogin(b.dataset.webLogin);
    });
  });
}

/** 原生网页验证完成后的回调（App 注入调用） */
export async function handleWebLoginDone(jsonString) {
  let payload = {};
  try { payload = JSON.parse(jsonString || '{}'); } catch { payload = {}; }
  const siteId = payload.site;
  const ok = payload.ok !== false;
  try {
    // 原生 webLogin 把 Cookie 写进后端后，前端必须重新拉取 config（含 auth）+ authStatus，
    // 否则后续任何自动保存都会用旧 config 覆盖后端登录态
    await refreshConfig();
    await refreshAuthStatus();
    markAuthFresh();
  } catch (e) { console.warn('[bridge] refresh after webLogin failed', e); }
  if (ok) toast(`${siteId ? siteId + ' ' : ''}网页验证完成，Cookie 已保存`, { type: 'success', duration: 2600 });
  else toast('网页验证未完成，可稍后在设置中重试', { type: 'error', duration: 2600 });
  // 模拟成功时给后端一个落盘窗口，然后刷新当前视图
  await new Promise((r) => setTimeout(r, 500));
  try {
    const { reload } = await import('./router.js');
    reload();
  } catch { /* noop */ }
}
