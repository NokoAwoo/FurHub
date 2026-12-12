// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/artist.js — 画师主页 v1.2：banner / 紧凑统计 / 站内关注 / 作品瀑布流 */
import { api } from '../api.js';
import { icon } from '../icons.js';
import { go, back, navAttr } from '../router.js';
import { site, isBlacklisted } from '../store.js';
import { Masonry, siteBadge, avatarTile, observeImages, animateIn } from '../cards.js';
import { InfiniteLoader } from '../gestures.js';
import { skeletonDetail, errorState, toast, burstAt, openSheet } from '../ui.js';
import { esc, fmtNum, stripHtml, store as localStorage } from '../util.js';
import { getList, setList, listKey } from '../listcache.js';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const STAT_LABEL = {
  '作品': '作品', 'submissions': '作品', '关注者': '关注者', 'followers': '关注者', 'watchers': '关注者',
  '关注': '关注中', 'watching': '关注中', '注册': '注册时间', '注册时间': '注册时间', '加入时间': '注册时间',
  'joined': '注册时间', '身份': '身份', 'title': '身份', 'views': '浏览', '浏览': '浏览', 'favorites': '收藏', '收藏': '收藏',
};

export const view = {
  name: 'artist',
  render(ctx) {
    ctx.setMode('detail');
    const siteId = ctx.params.site;
    const name = ctx.params.name;
    const key = listKey('artist', ctx.params);
    const cached = getList(key);

    const el = document.createElement('div');
    el.className = 'page artist-page';
    el.innerHTML = `<div class="artist-skeleton">${skeletonDetail()}</div>`;
    ctx.topbar({ title: '画师', back: true, backFn: () => back(), transparent: true });

    let destroyed = false;
    let masonry = null;
    let loader = null;
    let artistData = cached?.artist || null;
    let feedItems = cached?.items || [];
    let page = cached?.page || 1;
    let hasMore = cached?.hasMore ?? true;
    let actionState = cached?.actionState || null;
    let following = false;

    ctx.onCleanup(() => { destroyed = true; loader?.destroy(); masonry?.destroy(); });

    if (!siteId || !name) {
      el.innerHTML = errorState({ title: '画师参数缺失', desc: '请从作品详情进入画师页' });
      return el;
    }

    const actionTargetId = () => artistData?.author?.id || artistData?.author?.name || name;

    (async () => {
      if (cached?.artist) { render(cached.artist, feedItems); loadAction(); return; }
      try {
        const resp = await api.artist({ site: siteId, name, page: 1 });
        if (destroyed) return;
        artistData = resp.artist;
        feedItems = (artistData.feed?.items || []).filter((it) => !isBlacklisted(it));
        page = 1;
        hasMore = !!artistData.feed?.hasMore;
        render(artistData, feedItems);
        loadAction();
      } catch (e) {
        if (destroyed) return;
        el.innerHTML = `<div class="artist-error">${errorState({
          title: e.status === 400 ? '该站不支持画师页' : '画师页加载失败',
          desc: e.message || '网络开小差了',
          retryAction: 'retry-artist',
        })}</div>`;
        el.querySelector('[data-action="retry-artist"]')?.addEventListener('click', () => { location.reload(); });
      }
    })();

    async function loadAction() {
      try {
        const resp = await api.getAction({ site: siteId, id: actionTargetId() });
        actionState = resp?.state || null;
        following = !!(actionState?.following ?? artistData?.isFollowing ?? localFollowing());
        if (!destroyed) updateFollowUI();
      } catch {
        actionState = null;
        following = !!(artistData?.isFollowing ?? localFollowing());
        if (!destroyed) updateFollowUI();
      }
    }

    function localFollowing() {
      return localStorage.get('follow.' + siteId + ':' + (artistData?.author?.name || name), false);
    }

    function cleanBio(raw) {
      if (!raw) return '';
      let text = stripHtml(String(raw));
      // e621 tag wiki 常见伪链接/缩略图文本：thumb #123、!image 123、[img] 等，全部清掉
      text = text
        .replace(/\bthumb\s*#\d+/gi, '')
        .replace(/!\[?\d+\]?/g, '')
        .replace(/\[img\][^[]*\[\/img\]/gi, '')
        .replace(/\[url[^\]]*\][^[]*\[\/url\]/gi, '')
        .replace(/https?:\/\/\S+/g, '')
        .replace(/\s{2,}/g, ' ')
        .trim();
      return text;
    }

    function shouldShowFollow() {
      if (actionState) return actionState.canFollow === true || actionState.following === true;
      return artistData?.isFollowing != null;
    }

    function cleanStats(stats) {
      const out = [];
      for (const [rawKey, rawVal] of Object.entries(stats || {})) {
        if (rawVal == null) continue;
        const label = STAT_LABEL[String(rawKey).toLowerCase()] || STAT_LABEL[rawKey] || String(rawKey);
        const val = String(rawVal).trim();
        if (!val) continue;
        const junk = UUID_RE.test(val) || /^[0-9a-f]{24,}$/i.test(val) || val.length > 34;
        out.push({ label, value: val, junk, display: junk ? val.slice(0, 12) + '…' : val });
        if (out.length >= 6) break;
      }
      return out;
    }

    function render(artist, items) {
      const s = site(siteId);
      const a = artist.author || { name };
      const displayName = a.name || name;
      const feedHasMore = hasMore;
      ctx.topbar({ title: displayName, back: true, backFn: () => back(), transparent: true });
      const stats = cleanStats(artist.stats || {});
      const cover = items[0]?.preview || items[0]?.thumbnail || artist.feed?.items?.[0]?.preview || '';
      const bio = cleanBio(artist.bio);
      const bioLong = bio.length > 400;
      const showFollow = shouldShowFollow();
      el.innerHTML = `
        <div class="artist-banner ${cover ? '' : 'no-cover'}" style="--sc:${s.color}">
          ${cover ? `<img class="artist-banner-img" src="${esc(cover)}" alt="" aria-hidden="true" loading="lazy" decoding="async">` : ''}
          <div class="artist-banner-fade"></div>
          <div class="artist-banner-glow"></div>
        </div>
        <div class="artist-content">
          <div class="artist-head">
            <div class="artist-avatar-ring" style="--sc:${s.color}">
              ${avatarTile(a, siteId, { cls: 'artist-avatar' })}
            </div>
            <div class="artist-identity">
              <h1 class="artist-name">${esc(displayName)}</h1>
              <div class="artist-meta">${siteBadge(siteId)}${a.id && a.id !== displayName ? `<span class="artist-uid" data-copy="${esc(a.id)}">@${esc(a.id)}</span>` : ''}</div>
            </div>
          </div>
          <div class="artist-actions">
            <button class="btn ${following ? 'btn-glass' : 'btn-primary'} grow" data-follow aria-pressed="${following}" ${showFollow ? '' : 'hidden'}>
              ${icon(following ? 'check' : 'plus', 17)}<span data-follow-label>${following ? '已关注' : '关注画师'}</span>
            </button>
            <button class="btn btn-glass btn-icon" data-share aria-label="分享画师">${icon('share', 18)}</button>
          </div>
          ${bio ? `<div class="artist-bio-wrap">
            <p class="artist-bio ${bioLong ? 'clamped' : ''}" data-artist-bio>${esc(bio)}</p>
            ${bioLong ? `<button class="artist-bio-toggle" data-bio-toggle>展开全部${icon('chevronDown', 14)}</button>` : ''}
          </div>` : ''}
          ${stats.length ? `<div class="artist-stats-line">
            ${stats.map((st) => `<button class="artist-stat-chip ${st.junk ? 'junk' : ''}" data-stat-label="${esc(st.label)}" data-stat-value="${esc(st.value)}">
              <span class="as-label">${esc(st.label)}</span><b class="as-value">${esc(st.display)}</b>
            </button>`).join('')}
          </div>` : ''}
          ${artist.links?.length ? `<div class="artist-links">
            ${artist.links.map((l) => `<a class="chip artist-link" href="${esc(l.url)}" target="_blank" rel="noopener noreferrer">${icon('link', 13)}${esc(l.title)}</a>`).join('')}
          </div>` : ''}
          <div class="artist-divider"></div>
          <div class="section-head" style="padding-inline:0">
            <div>
              <div class="section-title">${icon('grid', 17)}作品</div>
              <div class="section-sub">${fmtNum(artist.feed?.total ?? items.length)} 件作品</div>
            </div>
          </div>
          <div class="artist-feed" data-feed></div>
          <div class="feed-sentinel" data-sentinel></div>
        </div>
      `;
      const feedEl = el.querySelector('[data-feed]');
      const grid = document.createElement('div');
      grid.className = 'artist-grid';
      feedEl.appendChild(grid);
      masonry = new Masonry(grid, { gap: 12, minColW: 168 });
      masonry.addMany(items);
      requestAnimationFrame(() => { observeImages(grid); animateIn(masonry.nodes, 16, 220); });

      // 统计字段：点击复制（垃圾字段也优雅展示）
      el.querySelectorAll('.artist-stat-chip').forEach((btn) => btn.addEventListener('click', async () => {
        try {
          await navigator.clipboard.writeText(btn.dataset.statValue);
          toast(`已复制${btn.dataset.statLabel}：${btn.dataset.statValue.slice(0, 28)}`, { type: 'success', duration: 1600 });
        } catch { toast('复制失败', { type: 'error' }); }
      }));
      el.querySelectorAll('[data-copy]').forEach((n) => n.addEventListener('click', async () => {
        try { await navigator.clipboard.writeText(n.dataset.copy); toast('已复制 ID', { type: 'success' }); } catch { /* 忽略 */ }
      }));

      bindFollow(artist, a);
      bindBioToggle();
      updateFollowUI();
      initFeed(artist, feedEl);
      setList(key, { artist, items: [...items], page, hasMore, actionState });
    }

    function bindBioToggle() {
      const btn = el.querySelector('[data-bio-toggle]');
      const bioEl = el.querySelector('[data-artist-bio]');
      if (!btn || !bioEl) return;
      btn.addEventListener('click', () => {
        const clamped = bioEl.classList.toggle('clamped');
        btn.innerHTML = clamped ? `展开全部${icon('chevronDown', 14)}` : `收起${icon('chevronUp', 14)}`;
      });
    }

    function updateFollowUI() {
      const btn = el.querySelector('[data-follow]');
      if (!btn) return;
      const show = shouldShowFollow();
      btn.hidden = !show;
      if (!show) return;
      btn.className = `btn ${following ? 'btn-glass' : 'btn-primary'} grow`;
      btn.setAttribute('aria-pressed', String(following));
      const label = btn.querySelector('[data-follow-label]');
      if (label) label.textContent = following ? '已关注' : '关注画师';
      btn.innerHTML = btn.innerHTML.replace(/<svg[\s\S]*?<\/svg>/, icon(following ? 'check' : 'plus', 17));
    }

    function bindFollow(artist, a) {
      const btn = el.querySelector('[data-follow]');
      btn?.addEventListener('click', async () => {
        const target = actionTargetId();
        const canSiteFollow = actionState?.canFollow;
        try {
          if (canSiteFollow) {
            btn.classList.add('loading');
            const want = !following;
            const resp = await api.interact({ site: siteId, id: target, action: want ? 'follow' : 'unfollow' });
            if (resp?.ok && resp.state) {
              actionState = resp.state;
              following = !!resp.state.following;
            } else {
              toast(resp?.message || '关注失败', { type: 'error' });
              if (/登录|login|auth/i.test(resp?.message || '')) promptLogin();
              btn.classList.remove('loading');
              return;
            }
            btn.classList.remove('loading');
            toast(following ? `已关注 ${a.name}` : '已取消关注', { type: 'success', duration: 1500 });
          } else {
            following = !following;
            localStorage.set('follow.' + siteId + ':' + a.name, following);
            toast(following ? `已在本地关注 ${a.name}` : '已取消关注', { type: 'success', duration: 1500 });
          }
          if (following) burstAt(btn, { count: 10, kind: 'star' });
          updateFollowUI();
          patchCache();
        } catch (e) {
          btn.classList.remove('loading');
          toast(e.message || '关注失败', { type: 'error' });
          if (/登录|login|auth/i.test(e.message || '')) promptLogin();
        }
      });
      el.querySelector('[data-share]')?.addEventListener('click', async () => {
        const url = `${location.origin}${location.pathname}?p=artist&site=${encodeURIComponent(siteId)}&name=${encodeURIComponent(a.name)}`;
        try {
          if (navigator.share) await navigator.share({ title: `${a.name} · FurHub`, url });
          else { await navigator.clipboard.writeText(url); toast('链接已复制', { type: 'success' }); }
        } catch { /* 取消 */ }
      });
    }

    function promptLogin() {
      openSheet({
        title: '需要登录',
        body: `<div class="state-desc" style="text-align:center;padding:6px 0 10px">关注画师需要先登录 ${esc(site(siteId).name)}，登录后状态会与站点同步。</div>`,
        foot: (() => {
          const d = document.createElement('div');
          d.className = 'sheet-actions';
          d.innerHTML = `<button class="btn btn-primary grow" data-go-login>${icon('key', 16)}去登录</button>`;
          d.querySelector('[data-go-login]').addEventListener('click', () => go('settings', { section: 'sites', site: siteId }));
          return d;
        })(),
      });
    }

    function patchCache() {
      setList(key, { artist: artistData, items: [...masonry?.items || feedItems], page, hasMore, actionState });
    }

    function initFeed(artist, feedEl) {
      const sentinel = el.querySelector('[data-sentinel]');
      if (!feedEl || !sentinel) return;
      if (!hasMore) { sentinel.innerHTML = `<span class="feed-end">— 已经到底啦 —</span>`; loader = null; return; }
      loader = new InfiniteLoader({
        sentinel,
        viewEl: document.getElementById('view'),
        load: async () => {
          try {
            const next = await api.artist({ site: siteId, name, page: page + 1 });
            if (destroyed) return false;
            const newItems = (next.artist?.feed?.items || []).filter((it) => !isBlacklisted(it));
            page += 1;
            hasMore = !!next.artist?.feed?.hasMore;
            if (next.artist) artistData = { ...artistData, ...next.artist, feed: next.artist.feed };
            masonry?.addMany(newItems);
            feedItems = [...(masonry?.items || feedItems)];
            requestAnimationFrame(() => { observeImages(feedEl); });
            patchCache();
            return hasMore;
          } catch (e) {
            toast(e.message || '加载失败', { type: 'error' });
            return true;
          }
        },
      });
    }

    return el;
  },
};
