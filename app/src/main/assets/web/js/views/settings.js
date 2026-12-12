// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/settings.js — 设置：外观 / 内容安全 / 站点登录 / AI 厂商 / 数据缓存 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { back, go } from '../router.js';
import {
  state, site, updateConfig, persistConfig, setSiteEnabled, setAuthStatus, authOf, loggedInSites,
  upsertProvider, removeProvider, on as onStore, applyTheme,
  refreshConfig, refreshAuthStatus, markAuthFresh,
} from '../store.js';
import { siteBadge } from '../cards.js';
import { openSheet, toast, confirmSheet, flashSaved } from '../ui.js';
import { WEB_LOGIN, native, startWebLogin } from '../bridge.js';
import { esc, store as ls, fmtNum, uid, debounce, hexA } from '../util.js';

const ACCENTS = ['#22d3ee', '#a78bfa', '#f472b6', '#fbbf24', '#34d399', '#60a5fa', '#fb7185', '#f97316'];
const THEMES = [
  { id: 'dark', label: '深色', icon: 'moon' },
  { id: 'light', label: '浅色', icon: 'sun' },
  { id: 'auto', label: '跟随系统', icon: 'cpu' },
];
const QUALITY = [
  { id: 'thumb', label: '缩略图', desc: '省流量' },
  { id: 'preview', label: '预览图', desc: '推荐' },
  { id: 'full', label: '原图', desc: '最清晰' },
];
const STYLE_LABELS = { openai: 'OpenAI 兼容', anthropic: 'Anthropic', gemini: 'Gemini' };

export const view = {
  name: 'settings',
  render(ctx) {
    const cfg = state.config;
    const section = ctx.params.section || '';
    let focusSite = ctx.params.site || '';
    const el = document.createElement('div');
    el.className = 'page settings-page';
    let destroyed = false;
    const saveEl = document.createElement('div');
    saveEl.className = 'settings-save-pill';
    saveEl.innerHTML = `${icon('check', 13)}已自动保存`;

    ctx.topbar({ title: '设置', sub: '外观 · 账号 · AI · 缓存', back: true, backFn: () => back() });

    el.innerHTML = `
      <div class="settings-intro">
        <div class="eyebrow">PREFERENCES</div>
        <h1>把 FurHub<br><span class="grad-text">调成你的样子</span></h1>
        <div class="sub">所有修改自动保存到本地服务，重启 App 后依然生效。</div>
      </div>

      <!-- 站点账号（置顶，最常用入口） -->
      <section class="settings-group" id="accounts">
        <div class="settings-group-head">${icon('key', 17)}<span>站点账号</span><em class="settings-count">${loggedInSites().length} 个已连接</em></div>
        <div class="connect-card">
          <div class="cc-head">${icon('shield', 16)}<b>首次使用？先连接站点</b></div>
          <div class="cc-desc">FurAffinity 需要先在手机里完成一次 Cloudflare 网页验证；Pixiv 登录后可解锁 R18 与关注流。验证由 APK 原生页面完成，Cookie 自动保存。</div>
          <div class="cc-actions">
            ${Object.entries(WEB_LOGIN).filter(([id]) => state.sites.some((x) => x.id === id)).map(([id, cfg]) => {
              const a = authOf(id);
              const label = id === 'furaffinity' ? (a.loggedIn ? '已连接 · 可直连' : '未验证 · 首次需要网页验证') : (a.loggedIn ? '已登录 · R18 已解锁' : '未登录 · 网页登录解锁 R18');
              return `<button class="connect-btn" data-web-login="${esc(id)}" style="--sc:${site(id).color}">
                <span class="connect-ic">${icon(id === 'furaffinity' ? 'shield' : 'key', 19)}</span>
                <span class="grow"><b>${esc(cfg.label)}</b><span class="${a.loggedIn ? 'on' : ''}">${esc(label)}</span></span>
                ${icon('chevronRight', 16)}
              </button>`;
            }).join('')}
          </div>
          <button class="cc-more" data-jump-sites>查看全部站点与登录方式 ${icon('chevronRight', 14)}</button>
        </div>
      </section>

      <!-- 外观 -->
      <section class="settings-group" id="appearance">
        <div class="settings-group-head">${icon('palette', 17)}<span>外观</span></div>
        <div class="settings-card">
          <div class="setting-row column">
            <div class="setting-text"><b>主题</b><span>深色模式为默认的霓虹兽圈风格</span></div>
            <div class="seg seg-block" data-seg="theme">
              <span class="seg-thumb"></span>
              ${THEMES.map((t) => `<button class="seg-btn ${cfg.theme === t.id ? 'active' : ''}" data-theme="${t.id}">${icon(t.icon, 13)}${t.label}</button>`).join('')}
            </div>
          </div>
          <div class="setting-divider"></div>
          <div class="setting-row column">
            <div class="setting-text"><b>主题色</b><span>影响按钮、选中态与光晕颜色</span></div>
            <div class="accent-row" data-accent-row>
              ${ACCENTS.map((c) => `<button class="accent-swatch ${cfg.accent?.toLowerCase() === c ? 'active' : ''}" data-accent="${c}" style="--sw:${c}" aria-label="主题色 ${c}"><i></i></button>`).join('')}
              <label class="accent-custom" style="--sw:${esc(cfg.accent || '#22d3ee')}">
                <input type="color" value="${esc(cfg.accent || '#22d3ee')}" data-accent-input aria-label="自定义主题色">
                ${icon('plus', 16)}
              </label>
            </div>
          </div>
        </div>
      </section>

      <!-- 内容与安全 -->
      <section class="settings-group" id="content">
        <div class="settings-group-head">${icon('shield', 17)}<span>内容与安全</span></div>
        <div class="settings-card">
          <div class="setting-row">
            <div class="setting-text"><b>显示 NSFW 内容</b><span>关闭后后端会过滤 R18 / 敏感作品</span></div>
            <button class="switch ${cfg.showNsfw ? 'on' : ''}" data-switch="showNsfw" role="switch" aria-checked="${!!cfg.showNsfw}" aria-label="显示 NSFW"></button>
          </div>
          <div class="setting-divider"></div>
          <div class="setting-row ${cfg.showNsfw ? '' : 'row-disabled'}">
            <div class="setting-text"><b>NSFW 模糊</b><span>命中敏感评级时打码，点击后显示</span></div>
            <button class="switch ${cfg.blurNsfw ? 'on' : ''} ${cfg.showNsfw ? '' : 'disabled'}" data-switch="blurNsfw" role="switch" aria-checked="${!!cfg.blurNsfw}" aria-label="NSFW 模糊"></button>
          </div>
          <div class="setting-divider"></div>
          <div class="setting-row">
            <div class="setting-text"><b>只显示兽人内容</b><span>通用站点（Pixiv、Rule 34）只显示兽人 / 兽人相关作品，后端查询时自动加兽圈标签过滤</span></div>
            <button class="switch ${cfg.furryOnly !== false ? 'on' : ''}" data-switch="furryOnly" role="switch" aria-checked="${cfg.furryOnly !== false}" aria-label="只显示兽人内容"></button>
          </div>
          <div class="setting-divider"></div>
          <div class="setting-row column">
            <div class="setting-text"><b>瀑布流图片质量</b><span>移动网络下建议使用缩略图</span></div>
            <div class="seg seg-block" data-seg="quality">
              <span class="seg-thumb"></span>
              ${QUALITY.map((q) => `<button class="seg-btn ${cfg.imageQuality === q.id ? 'active' : ''}" data-quality="${q.id}">${q.label}</button>`).join('')}
            </div>
          </div>
          <div class="setting-divider"></div>
          <div class="setting-row column">
            <div class="setting-text"><b>本地标签黑名单</b><span>命中标签的作品会被隐藏（${(cfg.blacklistTags || []).length} 个）</span></div>
            <div class="bl-editor" data-bl-editor></div>
          </div>
        </div>
      </section>

      <!-- 站点与登录 -->
      <section class="settings-group" id="sites">
        <div class="settings-group-head">${icon('layers', 17)}<span>站点账号与登录</span><em class="settings-count">${state.sites.length}</em></div>
        <div class="settings-hint">${icon('info', 13)} 能力矩阵决定每个站点可用的功能；灰色开关表示该站点不支持的入口不会出现。</div>
        <div class="site-settings" data-sites></div>
      </section>

      <!-- AI 翻译 -->
      <section class="settings-group" id="ai">
        <div class="settings-group-head">${icon('brain', 17)}<span>AI 翻译</span><em class="settings-count">${(cfg.aiProviders || []).length}</em></div>
        <div class="settings-hint">${icon('info', 13)} 阅读小说时按段落流式翻译。支持 OpenAI / Anthropic / Gemini 兼容接口，Key 只保存在本机。</div>
        <div class="providers" data-providers></div>
      </section>

      <!-- 数据与缓存 -->
      <section class="settings-group" id="data">
        <div class="settings-group-head">${icon('layers', 17)}<span>数据与缓存</span></div>
        <div class="settings-card">
          <div class="setting-row">
            <div class="setting-text"><b>清理本地缓存</b><span>译文缓存、阅读进度、最近搜索（不影响账号与收藏）</span></div>
            <button class="btn btn-sm btn-glass" data-clear-cache>清理</button>
          </div>
          <div class="setting-divider"></div>
          <div class="setting-row">
            <div class="setting-text"><b>重新读取服务配置</b><span>从本地服务同步最新配置</span></div>
            <button class="btn btn-sm btn-glass" data-reload-config>同步</button>
          </div>
          ${state.mode === 'mock' ? `<div class="setting-divider"></div>
          <div class="setting-row">
            <div class="setting-text"><b>重置 mock 数据</b><span>恢复默认收藏 / 历史 / 登录状态（仅开发 mock）</span></div>
            <button class="btn btn-sm btn-glass" data-reset-mock>重置</button>
          </div>` : ''}
          <div class="setting-divider"></div>
          <div class="setting-row">
            <div class="setting-text"><b>测试连接</b><span>检查本地服务 / API 是否可达</span></div>
            <button class="btn btn-sm btn-glass" data-ping>测试</button>
          </div>
        </div>
      </section>

      <!-- 诊断 -->
      <section class="settings-group" id="diagnostics">
        <div class="settings-group-head">${icon('cpu', 17)}<span>诊断</span></div>
        <div class="settings-card">
          <div class="setting-row">
            <div class="setting-text"><b>诊断信息</b><span>版本 / 运行模式 / 最近前端错误 / 后端日志，方便反馈问题</span></div>
            <button class="btn btn-sm btn-glass" data-diagnostics>查看</button>
          </div>
        </div>
        <div class="settings-hint">${icon('shield', 13)} 诊断内容不含 Cookie 与 API Key。</div>
      </section>

      <!-- 关于 -->
      <section class="settings-group" id="about">
        <div class="settings-group-head">${icon('info', 17)}<span>关于</span></div>
        <div class="about-card glass">
          <div class="about-logo"><img class="brand-icon" src="img/app-icon.png" alt="" onerror="this.remove()"><span class="brand-fb">F</span></div>
          <div class="grow">
            <div class="about-name grad-text">FurHub</div>
            <div class="about-meta">v${esc(state.version)} · ${state.mode === 'mock' ? 'MOCK 开发模式' : '本地服务'} · ${state.sites.length} 个站点</div>
          </div>
          <div class="about-badge">${state.mode === 'mock' ? 'MOCK' : 'LIVE'}</div>
        </div>
        <div class="about-note">纯静态 WebView 前端 · 数据来自各站点官方 / 第三方接口<br>为兽圈同好而作 · 请支持原站创作者</div>
      </section>

      <div class="settings-foot">${icon('heart', 13)} 所有设置均保存在本机</div>
    `;

    ctx.onCleanup(() => { destroyed = true; });

    /* ═══════════ 通用：自动保存提示 ═══════════ */
    el.prepend(saveEl);
    const offSaved = onStore('config-saved', () => {
      saveEl.classList.add('show');
      clearTimeout(saveEl._t);
      saveEl._t = setTimeout(() => saveEl.classList.remove('show'), 1400);
    });
    const offErr = onStore('config-error', (e) => toast('设置保存失败：' + (e?.message || '未知错误'), { type: 'error' }));
    const offAuth = onStore('auth', () => updateAuthPills());
    ctx.onCleanup(() => { offSaved(); offErr(); offAuth(); });

    function persistSafe() {
      persistConfig().catch(() => {});
    }

    /* ═══════════ 外观 ═══════════ */
    function updateSeg(seg, activeBtn) {
      const thumb = seg.querySelector('.seg-thumb');
      if (!thumb || !activeBtn) return;
      thumb.style.width = activeBtn.offsetWidth + 'px';
      thumb.style.transform = `translateX(${activeBtn.offsetLeft}px)`;
    }
    el.querySelectorAll('[data-seg]').forEach((seg) => {
      const active = seg.querySelector('.seg-btn.active');
      requestAnimationFrame(() => updateSeg(seg, active));
    });
    el.querySelectorAll('[data-theme]').forEach((b) => b.addEventListener('click', () => {
      updateConfig({ theme: b.dataset.theme });
      const seg = b.closest('[data-seg]');
      seg.querySelectorAll('.seg-btn').forEach((x) => x.classList.toggle('active', x === b));
      updateSeg(seg, b);
      toast(`主题：${b.textContent.trim()}`, { type: 'success', duration: 1200 });
    }));
    el.querySelectorAll('[data-accent]').forEach((b) => b.addEventListener('click', () => {
      updateConfig({ accent: b.dataset.accent });
      el.querySelectorAll('.accent-swatch').forEach((s) => s.classList.toggle('active', s === b));
      b.animate([{ transform: 'scale(1)' }, { transform: 'scale(1.35)' }, { transform: 'scale(1)' }], { duration: 420, easing: 'cubic-bezier(.34,1.56,.64,1)' });
      const custom = el.querySelector('.accent-custom');
      if (custom) custom.style.setProperty('--sw', b.dataset.accent);
    }));
    const persistAccent = debounce(() => persistConfig().catch(() => {}), 550);
    el.querySelector('[data-accent-input]')?.addEventListener('input', (e) => {
      updateConfig({ accent: e.target.value }, { save: false });
      el.querySelector('.accent-custom')?.style.setProperty('--sw', e.target.value);
      persistAccent();
    });

    /* ═══════════ 内容安全 ═══════════ */
    el.querySelectorAll('[data-switch]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const key = btn.dataset.switch;
        const next = !state.config[key];
        updateConfig({ [key]: next });
        btn.classList.toggle('on', next);
        btn.setAttribute('aria-checked', String(next));
        if (key === 'showNsfw') {
          const blurRow = el.querySelector('[data-switch="blurNsfw"]');
          blurRow?.classList.toggle('disabled', !next);
          blurRow?.closest('.setting-row')?.classList.toggle('row-disabled', !next);
        }
        toast(next ? '已开启' : '已关闭', { type: 'success', duration: 1000 });
      });
    });
    el.querySelectorAll('[data-quality]').forEach((b) => b.addEventListener('click', () => {
      updateConfig({ imageQuality: b.dataset.quality });
      const seg = b.closest('[data-seg]');
      seg.querySelectorAll('.seg-btn').forEach((x) => x.classList.toggle('active', x === b));
      updateSeg(seg, b);
      toast(`图片质量：${b.textContent.trim()}`, { type: 'success', duration: 1200 });
    }));

    /* ═══════════ 黑名单编辑器 ═══════════ */
    function renderBlacklistEditor() {
      const wrap = el.querySelector('[data-bl-editor]');
      if (!wrap) return;
      const list = state.config.blacklistTags || [];
      wrap.innerHTML = `
        <div class="bl-chips">
          ${list.length ? list.map((t) => `<span class="bl-chip">#${esc(t)}<button data-bl-rm="${esc(t)}" aria-label="移除 ${esc(t)}">${icon('close', 12)}</button></span>`).join('') : '<span class="tiny faint">暂无屏蔽标签</span>'}
        </div>
        <form class="bl-add" data-bl-form>
          <div class="field field-sm">${icon('hash', 15)}<input data-bl-input placeholder="添加标签，回车确认" aria-label="添加屏蔽标签"></div>
          <button class="btn btn-sm btn-primary" type="submit">添加</button>
        </form>`;
      const add = (raw) => {
        const t = String(raw || '').trim().replace(/^#/, '').toLowerCase();
        if (!t) return;
        const cur = state.config.blacklistTags || [];
        if (cur.some((x) => x.toLowerCase() === t)) { toast('已存在', { type: 'info' }); return; }
        updateConfig({ blacklistTags: [...cur, t] });
        renderBlacklistEditor();
        const countEl = el.querySelector('#content .setting-text span');
        if (countEl) countEl.textContent = `命中标签的作品会被隐藏（${(state.config.blacklistTags || []).length} 个）`;
      };
      wrap.querySelector('[data-bl-form]')?.addEventListener('submit', (e) => { e.preventDefault(); add(wrap.querySelector('[data-bl-input]').value); });
      wrap.querySelectorAll('[data-bl-rm]').forEach((b) => b.addEventListener('click', () => {
        updateConfig({ blacklistTags: (state.config.blacklistTags || []).filter((t) => t !== b.dataset.blRm) });
        renderBlacklistEditor();
      }));
    }
    renderBlacklistEditor();

    /* ═══════════ 站点与登录 ═══════════ */
    const sitesWrap = el.querySelector('[data-sites]');
    function siteCaps(s) {
      const caps = s.caps || [];
      return caps.slice(0, 6).map((c) => `<span class="cap-tag">${esc(c)}</span>`).join('') +
        (caps.length > 6 ? `<span class="cap-tag more">+${caps.length - 6}</span>` : '');
    }
    function loginPanelHTML(s) {
      const a = authOf(s.id);
      const modes = s.loginModes || [];
      const auth = state.config.auth?.[s.id] || {};
      const formHTML = [];
      if (modes.includes('password')) {
        formHTML.push(`<form class="login-form" data-login-form="${esc(s.id)}" data-mode="password">
          <div class="login-form-title">${icon('key', 14)}账号密码登录</div>
          <div class="field field-sm">${icon('user', 15)}<input name="username" placeholder="用户名" autocomplete="username" value="${esc(auth.username || '')}" aria-label="用户名"></div>
          <div class="field field-sm">${icon('lock', 15)}<input name="password" type="password" placeholder="密码" autocomplete="current-password" aria-label="密码"></div>
          <button class="btn btn-sm btn-primary btn-block" type="submit">${icon('login', 15)}登录 ${esc(s.name)}</button>
          <div class="login-hint">${icon('shield', 12)} 凭据仅保存在本机服务，用于向源站发起请求</div>
        </form>`);
      }
      if (modes.includes('apikey')) {
        const isR34 = s.id === 'rule34';
        const userLabel = isR34 ? 'user_id' : '用户名';
        const hint = isR34
          ? 'Rule 34 需 user_id + API Key（网站 Account → Options 获取），保存后即可浏览 / 搜索'
          : '在站点账户设置里生成 API Key，保存后即可浏览需登录内容';
        formHTML.push(`<form class="login-form" data-login-form="${esc(s.id)}" data-mode="apikey">
          <div class="login-form-title">${icon('key', 14)}API Key 登录</div>
          <div class="field field-sm">${icon('user', 15)}<input name="username" placeholder="${isR34 ? 'user_id（数字 ID）' : '用户名（如 e621 用户名）'}" value="${esc(auth.username || '')}" aria-label="${userLabel}"></div>
          <div class="field field-sm">${icon('lock', 15)}<input name="apikey" type="password" placeholder="${isR34 ? 'API Key（api_key）' : 'API Key'}" value="${esc(auth.apiKey || '')}" aria-label="API Key"></div>
          <button class="btn btn-sm btn-primary btn-block" type="submit">${icon('check', 15)}保存 ${userLabel} + API Key</button>
          <div class="login-hint">${esc(hint)}</div>
        </form>`);
      }
      if (modes.includes('cookie')) {
        formHTML.push(`<form class="login-form" data-login-form="${esc(s.id)}" data-mode="cookie">
          <div class="login-form-title">${icon('key', 14)}Cookie 登录</div>
          <div class="field textarea field-sm"><textarea name="cookie" rows="3" placeholder="粘贴浏览器 Cookie，如 a=xxx; b=xxx" aria-label="Cookie">${esc(auth.cookie || '')}</textarea></div>
          <button class="btn btn-sm btn-primary btn-block" type="submit">${icon('check', 15)}保存 Cookie</button>
          <div class="login-hint">${icon('info', 12)} 在浏览器登录 ${esc(s.name)} 后，从开发者工具复制 Cookie 整段粘贴</div>
        </form>`);
      }
      if (!formHTML.length) formHTML.push(`<div class="login-empty">${icon('unlock', 18)}该站点无需登录即可浏览</div>`);
      const webCfg = WEB_LOGIN[s.id];
      return `
        <div class="site-auth-status">
          <span class="status ${a.loggedIn ? 'on' : 'off'}"></span>
          <span class="grow">${a.loggedIn ? `已登录 ${esc(a.displayName || '')} · ${esc(a.mode || '')}` : '未登录'}</span>
          ${a.loggedIn ? `<button class="btn btn-sm btn-ghost" data-logout="${esc(s.id)}">${icon('logout', 14)}退出</button>` : ''}
        </div>
        ${webCfg ? `<button class="web-login-btn" data-web-login="${esc(s.id)}">
          <span class="wl-icon">${icon('shield', 20)}</span>
          <span class="wl-text">
            <b>${esc(webCfg.label)}${a.loggedIn ? '（重新验证）' : '（推荐）'}</b>
            <span>${esc(webCfg.hint)}</span>
          </span>
          ${icon('chevronRight', 17)}
        </button>
        ${native.available ? '' : `<div class="login-hint" style="margin:2px 0 8px">${icon('info', 12)}浏览器环境无原生桥：可先使用下方 Cookie 表单手动粘贴</div>`}` : ''}
        ${a.loggedIn ? '' : formHTML.join('')}
        ${s.requiresAuthForNsfw ? `<div class="site-auth-note">${icon('lock', 12)}该站点需要登录后才能访问 NSFW 内容</div>` : ''}
        ${a.loggedIn ? `<div class="login-hint" style="margin-top:8px">${icon('checkCircle', 12)}凭据已保存在本机，可随时退出</div>` : ''}
      `;
    }
    function renderSites() {
      sitesWrap.innerHTML = state.sites.map((s) => {
        const enabled = state.config.enabledSites?.includes(s.id);
        const a = authOf(s.id);
        const expanded = focusSite === s.id;
        return `<div class="site-setting ${expanded ? 'expanded' : ''}" data-site-card="${esc(s.id)}" style="--sc:${s.color}">
          <div class="site-setting-head">
            <span class="site-dot"></span>
            <div class="site-setting-name grow">
              <b>${esc(s.name)}</b>
              <div class="site-caps">${siteCaps(s)}</div>
            </div>
            <span class="site-auth-pill ${a.loggedIn ? 'on' : ''}">${a.loggedIn ? '已登录' : '未登录'}</span>
            <button class="switch ${enabled ? 'on' : ''}" data-site-toggle="${esc(s.id)}" role="switch" aria-checked="${enabled}" aria-label="启用 ${esc(s.name)}"></button>
          </div>
          <button class="site-expand" data-site-expand="${esc(s.id)}">
            <span>${icon(a.loggedIn ? 'user' : 'login', 14)}账号与登录</span>
            ${icon('chevronDown', 15)}
          </button>
          <div class="site-login-panel" ${expanded ? '' : 'hidden'} data-site-panel="${esc(s.id)}">${loginPanelHTML(s)}</div>
        </div>`;
      }).join('');
      bindSites();
    }
    function bindSites() {
      sitesWrap.querySelectorAll('[data-site-toggle]').forEach((btn) => btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const id = btn.dataset.siteToggle;
        const next = !state.config.enabledSites?.includes(id);
        setSiteEnabled(id, next);
        btn.classList.toggle('on', next);
        btn.setAttribute('aria-checked', String(next));
        toast(next ? `已启用 ${site(id).name}` : `已停用 ${site(id).name}`, { type: 'success', duration: 1200 });
      }));
      sitesWrap.querySelectorAll('[data-site-expand]').forEach((btn) => btn.addEventListener('click', () => {
        const card = btn.closest('[data-site-card]');
        const panel = card.querySelector('[data-site-panel]');
        const wasHidden = panel.hidden;
        sitesWrap.querySelectorAll('.site-login-panel').forEach((p) => { p.hidden = true; p.closest('.site-setting')?.classList.remove('expanded'); });
        if (wasHidden) {
          panel.hidden = false;
          card.classList.add('expanded');
          requestAnimationFrame(() => card.scrollIntoView({ behavior: 'smooth', block: 'nearest' }));
        }
      }));
      sitesWrap.querySelectorAll('[data-logout]').forEach((btn) => btn.addEventListener('click', async () => {
        const id = btn.dataset.logout;
        btn.classList.add('loading');
        try {
          await api.logout({ site: id });
          await refreshAuth();
          toast(`已退出 ${site(id).name}`, { type: 'success' });
          renderSites();
        } catch (e) {
          toast(e.message || '退出失败', { type: 'error' });
        } finally { btn.classList.remove('loading'); }
      }));
      // 登录表单
      sitesWrap.querySelectorAll('form[data-login-form]').forEach((form) => {
        form.addEventListener('submit', async (e) => {
          e.preventDefault();
          const id = form.dataset.loginForm;
          const mode = form.dataset.mode;
          const btn = form.querySelector('button[type="submit"]');
          const fd = new FormData(form);
          btn?.classList.add('loading');
          try {
            let resp = null;
            if (mode === 'password') {
              resp = await api.login({ site: id, username: fd.get('username'), password: fd.get('password') });
            } else if (mode === 'apikey') {
              const username = String(fd.get('username') || '').trim();
              const apiKey = String(fd.get('apikey') || '').trim();
              if (!username || !apiKey) throw new Error(`请填写 ${id === 'rule34' ? 'user_id 和 API Key' : '用户名和 API Key'}`);
              // 后端约定：apikey 站点也用 /api/auth/login，password 字段承载 API Key
              resp = await api.login({ site: id, username, password: apiKey });
            } else if (mode === 'cookie') {
              resp = await api.saveCookie({ site: id, cookie: fd.get('cookie') });
            }
            if (resp && resp.ok === false) throw new Error(resp.message || '登录失败');
            await refreshAuth();
            markAuthFresh();
            toast(resp?.message || `${site(id).name} 登录成功`, { type: 'success' });
            focusSite = id;
            renderSites();
            // 展开刚登录的站点
            const panel = sitesWrap.querySelector(`[data-site-panel="${CSS.escape(id)}"]`);
            if (panel) { panel.hidden = false; panel.closest('.site-setting')?.classList.add('expanded'); }
          } catch (err) {
            toast(err.message || '登录失败', { type: 'error' });
            form.querySelector('.login-hint')?.classList.add('error');
          } finally { btn?.classList.remove('loading'); }
        });
      });
    }
    /** authStatus 静默刷新后，仅更新角标/连接卡状态，避免整页重渲染打断输入 */
    function updateAuthPills() {
      sitesWrap?.querySelectorAll('[data-site-card]').forEach((card) => {
        const id = card.dataset.siteCard;
        const a = authOf(id);
        const pill = card.querySelector('.site-auth-pill');
        if (pill) {
          pill.textContent = a.loggedIn ? '已登录' : '未登录';
          pill.classList.toggle('on', !!a.loggedIn);
        }
      });
      el.querySelectorAll('[data-web-login]').forEach((btn) => {
        const id = btn.dataset.webLogin;
        const a = authOf(id);
        const status = btn.querySelector('.grow > span');
        if (!status) return;
        if (id === 'furaffinity') status.textContent = a.loggedIn ? '已连接 · 可直连' : '未验证 · 首次需要网页验证';
        else if (id === 'pixiv') status.textContent = a.loggedIn ? '已登录 · R18 已解锁' : '未登录 · 网页登录解锁 R18';
        status.classList.toggle('on', !!a.loggedIn);
      });
    }

    async function refreshAuth() {
      // 登录角标统一以 authStatus 为准；config.auth 同步刷新以更新表单预填
      try {
        await refreshAuthStatus();
        await refreshConfig();
      } catch { /* 忽略 */ }
    }
    renderSites();
    if (section === 'sites') {
      requestAnimationFrame(() => el.querySelector('#sites')?.scrollIntoView({ behavior: 'smooth', block: 'start' }));
      if (focusSite) {
        const card = sitesWrap.querySelector(`[data-site-card="${CSS.escape(focusSite)}"]`);
        if (card) {
          card.querySelector('[data-site-panel]').hidden = false;
          card.classList.add('expanded');
          requestAnimationFrame(() => card.scrollIntoView({ behavior: 'smooth', block: 'center' }));
        }
      }
    }

    // 统一网页验证按钮（置顶连接卡 + 站点面板共用，避免重复绑定）
    el.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-web-login]');
      if (!btn || !el.contains(btn)) return;
      e.preventDefault();
      e.stopPropagation();
      startWebLogin(btn.dataset.webLogin);
    });
    el.querySelector('[data-jump-sites]')?.addEventListener('click', () => {
      el.querySelector('#sites')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    });
    el.querySelector('[data-diagnostics]')?.addEventListener('click', () => openDiagnosticsSheet());

    /* ═══════════ 诊断 ═══════════ */
    async function openDiagnosticsSheet() {
      const body = document.createElement('div');
      body.className = 'diag-sheet';
      body.innerHTML = `<div class="skel-list">${'<div class="skel skel-text" style="width:80%"></div>'.repeat(6)}</div>`;
      const sheet = openSheet({ title: '诊断信息', sub: '用于反馈问题 · 不含 Cookie / API Key', body });
      const jsErrs = (window.__furhubErrors || []).slice(-12);
      let logLines = [];
      let logError = '';
      try {
        const r = await api.debugLogs();
        logLines = Array.isArray(r?.lines) ? r.lines : Array.isArray(r) ? r : [];
        if (!logLines.length) logError = '后端日志为空';
      } catch (e) {
        logError = e?.message || '诊断接口不可用（后端未提供 /api/debug/logs）';
      }
      if (destroyed) return;
      const info = [
        ['前端版本', `v${state.version}`],
        ['运行模式', state.mode],
        ['容器', native.available ? 'Android APK · WebView' : '浏览器 / Dev'],
        ['原生桥', native.available ? (native.version() || '可用') : '不可用'],
        ['视口', `${window.innerWidth}×${window.innerHeight} @${window.devicePixelRatio}x`],
        ['站点', `${state.sites.length} 个 · ${(state.config.enabledSites || []).length} 启用 · ${loggedInSites().length} 登录`],
        ['AI 厂商', `${(state.config.aiProviders || []).filter((x) => x.apiKey).length}/${(state.config.aiProviders || []).length} 已配置`],
        ['收藏 / 黑名单', `${state.favorites.length} / ${(state.config.blacklistTags || []).length}`],
        ['User Agent', navigator.userAgent],
      ];
      body.innerHTML = `
        <div class="diag-section">
          <div class="diag-title">${icon('info', 14)}应用信息</div>
          <div class="diag-table">${info.map(([k, v]) => `<div class="diag-row"><span>${esc(k)}</span><b class="mono">${esc(v)}</b></div>`).join('')}</div>
        </div>
        <div class="diag-section">
          <div class="diag-title">${icon('alertCircle', 14)}前端 JS 错误 <span class="diag-count">${jsErrs.length}</span></div>
          ${jsErrs.length ? `<pre class="diag-pre">${esc(jsErrs.map((e) => `[${new Date(e.time).toLocaleTimeString()}] [${e.type}] ${String(e.payload).slice(0, 300)}`).join('\n'))}</pre>` : `<div class="diag-empty">没有捕获到前端错误</div>`}
        </div>
        <div class="diag-section">
          <div class="diag-title">${icon('fileText', 14)}后端日志 <span class="diag-count">${logLines.length}</span></div>
          ${logError ? `<div class="diag-empty">${esc(logError)}</div>` : `<pre class="diag-pre">${esc(logLines.slice(-40).join('\n'))}</pre>`}
        </div>
        <div class="sheet-actions">
          <button class="btn btn-ghost grow" data-diag-refresh>${icon('refresh', 16)}刷新</button>
          <button class="btn btn-primary grow" data-diag-copy>${icon('copy', 16)}复制全部</button>
        </div>
      `;
      const copyText = () => [
        '=== FurHub 诊断 ===',
        ...info.map(([k, v]) => `${k}: ${v}`),
        '',
        '=== 前端 JS 错误 ===',
        jsErrs.length ? jsErrs.map((e) => `[${e.type}] ${String(e.payload).slice(0, 400)}`).join('\n') : '无',
        '',
        '=== 后端日志 ===',
        logError || logLines.slice(-40).join('\n'),
      ].join('\n');
      body.querySelector('[data-diag-copy]')?.addEventListener('click', async () => {
        try {
          await navigator.clipboard.writeText(copyText());
          toast('诊断信息已复制', { type: 'success' });
        } catch { toast('复制失败，请长按选择文本', { type: 'error' }); }
      });
      body.querySelector('[data-diag-refresh]')?.addEventListener('click', () => {
        sheet.close();
        openDiagnosticsSheet();
      });
    }

    /* ═══════════ AI 厂商 ═══════════ */
    const providersWrap = el.querySelector('[data-providers]');
    function renderProviders() {
      const list = state.config.aiProviders || [];
      const activeId = state.config.activeProviderId;
      providersWrap.innerHTML = `
        <div class="provider-list">
          ${list.map((p) => `<div class="provider-card ${p.id === activeId ? 'active' : ''}" data-provider-card="${esc(p.id)}">
            <button class="provider-radio" data-provider-active="${esc(p.id)}" aria-label="设为默认厂商" role="radio" aria-checked="${p.id === activeId}">
              ${p.id === activeId ? '<i></i>' : ''}
            </button>
            <div class="provider-main grow">
              <div class="provider-name">
                <b>${esc(p.name || '未命名')}</b>
                <span class="provider-configured ${p.apiKey ? 'on' : 'off'}">${p.apiKey ? '已配置' : '缺少 Key'}</span>
                ${p.id === activeId ? `<span class="provider-active-tag">默认</span>` : ''}
              </div>
              <div class="provider-meta">${esc(STYLE_LABELS[p.style] || p.style)} · ${esc(p.model || '未设置模型')}</div>
              <div class="provider-url ellipsis">${esc(p.baseUrl || '')}</div>
            </div>
            <div class="provider-actions">
              <button class="provider-action" data-provider-test="${esc(p.id)}" aria-label="测试">${icon('wifi', 16)}</button>
              <button class="provider-action" data-provider-edit="${esc(p.id)}" aria-label="编辑">${icon('edit', 16)}</button>
              <button class="provider-action danger" data-provider-del="${esc(p.id)}" aria-label="删除">${icon('trash', 16)}</button>
            </div>
          </div>`).join('')}
        </div>
        <button class="btn btn-glass btn-block provider-add" data-provider-add>${icon('plus', 17)}添加 AI 厂商</button>
        <div class="settings-hint" style="margin-top:10px">${icon('shield', 13)} API Key 由本地服务保存，仅用于翻译请求。</div>
      `;
      providersWrap.querySelectorAll('[data-provider-active]').forEach((btn) => btn.addEventListener('click', () => {
        updateConfig({ activeProviderId: btn.dataset.providerActive });
        persistSafe();
        renderProviders();
        toast('已切换默认厂商', { type: 'success', duration: 1200 });
      }));
      providersWrap.querySelectorAll('[data-provider-test]').forEach((btn) => btn.addEventListener('click', async () => {
        const id = btn.dataset.providerTest;
        btn.classList.add('loading');
        try {
          const r = await api.translateTest({ providerId: id });
          toast(r.message || (r.ok ? '连接正常' : '连接失败'), { type: r.ok ? 'success' : 'error', duration: 2600 });
        } catch (e) {
          toast(e.message || '测试失败', { type: 'error' });
        } finally { btn.classList.remove('loading'); }
      }));
      providersWrap.querySelectorAll('[data-provider-edit]').forEach((btn) => btn.addEventListener('click', () => {
        openProviderEditor((state.config.aiProviders || []).find((p) => p.id === btn.dataset.providerEdit));
      }));
      providersWrap.querySelectorAll('[data-provider-del]').forEach((btn) => btn.addEventListener('click', async () => {
        const p = (state.config.aiProviders || []).find((x) => x.id === btn.dataset.providerDel);
        if (!p) return;
        const ok = await confirmSheet({ title: '删除 AI 厂商', message: `确定删除「${p.name}」吗？已缓存的译文不受影响。`, confirmText: '删除', danger: true, icon: 'trash' });
        if (!ok) return;
        removeProvider(p.id);
        persistSafe();
        renderProviders();
        toast('已删除', { type: 'success' });
      }));
      providersWrap.querySelector('[data-provider-add]')?.addEventListener('click', () => openProviderEditor(null));
    }

    function openProviderEditor(existing) {
      const p = existing || { id: uid('provider'), name: '', style: 'openai', baseUrl: 'https://api.deepseek.com/v1', model: '', apiKey: '' };
      const body = document.createElement('div');
      body.className = 'provider-editor';
      body.innerHTML = `
        <label class="input-label">显示名称</label>
        <div class="field field-sm">${icon('sparkles', 15)}<input data-f="name" placeholder="如：DeepSeek" value="${esc(p.name)}"></div>
        <label class="input-label mt-12">接口格式</label>
        <div class="seg seg-block" data-style-seg>
          <span class="seg-thumb"></span>
          ${Object.entries(STYLE_LABELS).map(([id, label]) => `<button class="seg-btn ${p.style === id ? 'active' : ''}" data-style="${id}" type="button">${label}</button>`).join('')}
        </div>
        <label class="input-label mt-12">Base URL</label>
        <div class="field field-sm">${icon('link', 15)}<input data-f="baseUrl" placeholder="https://api.example.com/v1" value="${esc(p.baseUrl || '')}" inputmode="url"></div>
        <label class="input-label mt-12">模型</label>
        <div class="field field-sm">${icon('cpu', 15)}<input data-f="model" placeholder="如 deepseek-chat / gpt-4o-mini" value="${esc(p.model || '')}"></div>
        <label class="input-label mt-12">API Key</label>
        <div class="field field-sm">${icon('key', 15)}<input data-f="apiKey" type="password" placeholder="sk-..." value="${esc(p.apiKey || '')}" autocomplete="off"></div>
        <div class="login-hint">${icon('shield', 12)} Key 保存在本地服务配置中，不会上传到 FurHub。</div>
      `;
      const foot = document.createElement('div');
      foot.className = 'sheet-actions';
      foot.innerHTML = `<button class="btn btn-ghost grow" data-cancel>取消</button>
        <button class="btn btn-primary grow" data-save>${icon('check', 16)}保存</button>`;
      const sheet = openSheet({ title: existing ? '编辑 AI 厂商' : '添加 AI 厂商', body, foot });
      const seg = body.querySelector('[data-style-seg]');
      requestAnimationFrame(() => updateSeg(seg, seg.querySelector('.seg-btn.active')));
      let style = p.style;
      seg.querySelectorAll('[data-style]').forEach((b) => b.addEventListener('click', () => {
        style = b.dataset.style;
        seg.querySelectorAll('.seg-btn').forEach((x) => x.classList.toggle('active', x === b));
        updateSeg(seg, b);
      }));
      foot.querySelector('[data-cancel]').addEventListener('click', () => sheet.close());
      foot.querySelector('[data-save]').addEventListener('click', async () => {
        const name = body.querySelector('[data-f="name"]').value.trim();
        const baseUrl = body.querySelector('[data-f="baseUrl"]').value.trim();
        const model = body.querySelector('[data-f="model"]').value.trim();
        const apiKey = body.querySelector('[data-f="apiKey"]').value.trim();
        if (!name) { toast('请填写名称', { type: 'error' }); return; }
        if (!/^https?:\/\//i.test(baseUrl)) { toast('Base URL 需以 http(s):// 开头', { type: 'error' }); return; }
        if (!model) { toast('请填写模型名', { type: 'error' }); return; }
        upsertProvider({ ...p, name, style, baseUrl, model, apiKey });
        persistSafe();
        sheet.close();
        renderProviders();
        toast(existing ? '厂商已更新' : '厂商已添加', { type: 'success' });
      });
    }
    renderProviders();

    /* ═══════════ 数据与缓存 ═══════════ */
    el.querySelector('[data-clear-cache]')?.addEventListener('click', async () => {
      const ok = await confirmSheet({
        title: '清理本地缓存',
        message: '将清除译文缓存、阅读进度、最近搜索与偏好。收藏、历史与账号保存在本地服务中，不受影响。',
        confirmText: '清理', danger: true, icon: 'trash',
      });
      if (!ok) return;
      const n = ls.clearNamespace();
      toast(`已清理 ${n} 项本地缓存`, { type: 'success' });
    });
    el.querySelector('[data-reload-config]')?.addEventListener('click', async () => {
      try {
        const resp = await api.getConfig();
        if (resp?.config) {
          updateConfig(resp.config, { save: false });
          applyTheme();
          toast('配置已同步', { type: 'success' });
          location.reload();
        }
      } catch (e) { toast(e.message || '同步失败', { type: 'error' }); }
    });
    el.querySelector('[data-reset-mock]')?.addEventListener('click', async () => {
      const ok = await confirmSheet({ title: '重置 mock 数据', message: '收藏、历史、登录状态与配置都会恢复默认（仅 mock 服务器）。', confirmText: '重置', danger: true, icon: 'refresh' });
      if (!ok) return;
      try {
        await api.resetMock();
        toast('已重置，正在刷新…', { type: 'success', duration: 1500 });
        setTimeout(() => location.reload(), 600);
      } catch (e) { toast(e.message || '重置失败', { type: 'error' }); }
    });
    el.querySelector('[data-ping]')?.addEventListener('click', async (e) => {
      const btn = e.currentTarget;
      btn.classList.add('loading');
      const t0 = performance.now();
      try {
        const r = await api.ping();
        toast(`连接正常 · ${Math.round(performance.now() - t0)}ms · v${r.version}`, { type: 'success', duration: 2400 });
      } catch (err) {
        toast(err.message || '连接失败', { type: 'error' });
      } finally { btn.classList.remove('loading'); }
    });

    return el;
  },
};
