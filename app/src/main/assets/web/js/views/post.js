// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* views/post.js — 作品详情：全屏查看器 / 视频 / 系列链 / 简介翻译 / 站内互动 */
import { api, refUrl } from '../api.js';
import { icon } from '../icons.js';
import { go, back, navAttr } from '../router.js';
import {
  state, site, isFav, toggleFavorite, shouldBlur, effectiveImageQuality,
} from '../store.js';
import { siteBadge, ratingChip, avatarTile, statOrDash } from '../cards.js';
import {
  errorState, toast, burstAt, heartbeat, skeletonDetail, actionSheet, openSheet,
} from '../ui.js';
import { esc, fmtNum, fmtTime, sanitizeHtml, clamp, vibrate, store as ls } from '../util.js';
import {
  native, needsWebLogin, webLoginButton, bindWebLoginButtons,
  needsApiKeyHelp, apiKeyHelpButton, bindApiKeyButtons,
} from '../bridge.js';
import { openViewer } from '../viewer.js';
import { parsePostUrl, sourceLabel, extractSeries, bindDescriptionLinks } from '../series.js';

const KIND_LABEL = { image: '插画', video: '视频', story: '小说', music: '音乐', other: '作品' };
const isVideoUrl = (u) => /\.(webm|mp4|mov)(\?|#|$)/i.test(String(u || ''));

export const view = {
  name: 'post',
  render(ctx) {
    ctx.setMode('detail');
    const siteId = ctx.params.site;
    const id = ctx.params.id;
    ctx.topbar({ title: '', back: true, backFn: () => back(), transparent: true, actions: [] });

    const el = document.createElement('div');
    el.className = 'page detail-page';
    el.innerHTML = skeletonDetail();
    let destroyed = false;
    let detail = null;
    let actionState = null;
    let actionLoaded = false;
    let galleryScrollHandler = null;
    let series = null;
    let currentIndex = 0;
    let descTrans = { mode: 'original', text: '', loading: false };
    const prevTitle = document.title;

    ctx.onCleanup(() => {
      destroyed = true;
      if (galleryScrollHandler) {
        el.querySelector('[data-track]')?.removeEventListener('scroll', galleryScrollHandler);
      }
      document.title = prevTitle;
    });

    (async () => {
      if (!siteId || !id) {
        el.innerHTML = errorState({ title: '作品参数缺失', desc: '请从列表重新进入作品详情' });
        el.querySelector('[data-action="go-discover"]')?.addEventListener('click', () => go('discover'));
        return;
      }
      try {
        detail = (await api.post({ site: siteId, id })).detail;
      } catch (e) {
        if (destroyed) return;
        el.innerHTML = `<div class="detail-error-wrap">${errorState({
          title: e.status === 404 ? '作品不存在' : '作品加载失败',
          desc: e.message || '源站暂时不可用',
          retryAction: 'retry-detail',
          extra: needsWebLogin(siteId, e.message) ? webLoginButton(siteId, 'btn btn-glass') : '',
        })}</div>`;
        if (needsApiKeyHelp(siteId, e.message)) {
          el.querySelector('.state-actions')?.insertAdjacentHTML('beforeend', apiKeyHelpButton(siteId, 'btn btn-glass'));
        }
        bindWebLoginButtons(el);
        bindApiKeyButtons(el);
        el.querySelector('[data-action="retry-detail"]')?.addEventListener('click', () => {
          ctx.reload?.();
          location.reload();
        });
        return;
      }
      if (destroyed) return;
      render();
      loadAction();
    })();

    async function loadAction() {
      if (!siteId || !id) return;
      try {
        const resp = await api.getAction({ site: siteId, id });
        actionState = resp?.state || null;
      } catch { actionState = null; }
      actionLoaded = true;
      if (!destroyed) updateActionUI();
    }

    function render() {
      const item = detail.item || {};
      const images = (detail.images?.length ? detail.images : [{ full: item.preview || item.thumbnail || '' }]);
      const isStory = item.kind === 'story' || !!detail.novel;
      const isVideo = item.kind === 'video' || isVideoUrl(images[0]?.full) || isVideoUrl(item.url);
      const s = site(item.site);
      const blurred = shouldBlur(item.rating);
      const fav = isFav(item.site, item.id);
      const descHtml = sanitizeHtml(detail.descriptionHtml || '');
      const comments = detail.comments || [];
      const sources = detail.sources || [];
      const title = item.title || (isStory ? '无题小说' : '无题作品');
      series = extractSeries(descHtml, item.site, item.id, detail.descriptionText || '');
      const descLong = (detail.descriptionText || '').length > 220 || descHtml.length > 520;
      descTrans = { mode: 'original', text: '', loading: false };
      const cachedDesc = ls.get(`descTrans.${item.site}:${item.id}`, null);
      if (cachedDesc?.text) descTrans = { mode: 'original', text: cachedDesc.text, loading: false, providerId: cachedDesc.providerId };
      document.title = `${title} · FurHub`;
      ctx.topbar({ title, back: true, backFn: () => back(), transparent: true, actions: [] });
      currentIndex = 0;

      el.innerHTML = `
        ${isVideo ? videoMarkup(item, images[0], blurred) : galleryMarkup(item, images, blurred, isVideo)}
        <div class="detail-body">
          <div class="detail-sheet">
            ${seriesMarkup(series, item.site)}
            <div class="detail-topline">
              ${siteBadge(item.site)}
              ${ratingChip(item.rating)}
              <span class="kind-pill">${KIND_LABEL[item.kind] || (isVideo ? '视频' : '作品')}</span>
              <span class="detail-time">${fmtTime(item.createdAt)}</span>
            </div>
            <h1 class="detail-title">${esc(title)}</h1>

            ${item.author ? `<a class="author-row" ${navAttr('artist', { site: item.site, name: item.author.name })}>
              ${avatarTile(item.author, item.site, { cls: 'author-avatar' })}
              <span class="author-info grow">
                <b>${esc(item.author.name)}</b>
                <span>查看画师主页 · ${esc(s.name)}</span>
              </span>
              ${icon('chevronRight', 18)}
            </a>` : ''}

            <div class="stat-row detail-stats">
              <div class="stat" data-stat="score"><b>${statOrDash(item.score)}</b><span>分数</span></div>
              <div class="stat" data-stat="fav"><b>${statOrDash(item.favCount)}</b><span>收藏</span></div>
              <div class="stat"><b>${statOrDash(item.viewCount)}</b><span>浏览</span></div>
              <div class="stat"><b>${item.commentCount == null ? (comments.length ? fmtNum(comments.length) : '—') : fmtNum(item.commentCount)}</b><span>评论</span></div>
            </div>

            <div class="detail-actions">
              <button class="detail-action ${fav ? 'on' : ''}" data-fav aria-pressed="${fav}">
                <span class="da-icon">${icon(fav ? 'heartFill' : 'heart', 21)}</span>
                <span class="da-label">${fav ? '已收藏' : '收藏'}</span>
              </button>
              <button class="detail-action" data-download>
                <span class="da-icon">${icon('download', 21)}</span>
                <span class="da-label">下载</span>
              </button>
              <button class="detail-action" data-share>
                <span class="da-icon">${icon('share', 21)}</span>
                <span class="da-label">分享</span>
              </button>
              <a class="detail-action" href="${esc(item.url || '#')}" target="_blank" rel="noopener noreferrer">
                <span class="da-icon">${icon('external', 21)}</span>
                <span class="da-label">原站</span>
              </a>
            </div>

            <div class="detail-site-actions" data-site-actions hidden>
              <div class="vote-group" data-vote-group hidden>
                <button class="vote-btn" data-vote="up" aria-label="赞">
                  ${icon('thumbsUp', 17)}<span class="vote-count" data-score>${statOrDash(item.score)}</span>
                </button>
                <button class="vote-btn" data-vote="down" aria-label="踩">
                  ${icon('thumbsDown', 17)}
                </button>
              </div>
              <div class="site-action-hint" data-action-hint hidden>${icon('login', 13)}<span>登录后可收藏 / 投票</span><button class="site-action-login" data-login>去登录</button></div>
            </div>

            ${isStory ? `<button class="btn btn-primary btn-block mt-12" data-open-novel>${icon('bookOpen', 18)}打开沉浸阅读器</button>` : ''}

            ${item.tags?.length ? `<div class="detail-section">
              <div class="detail-section-head">
                <h2>${icon('tag', 16)}标签</h2>
                <button class="section-mini-btn" data-tag-more>管理</button>
              </div>
              <div class="tag-list">
                ${item.tags.map((t) => `<button class="chip tag-chip ripple" data-tag="${esc(t)}"><span class="hash">#</span>${esc(t)}</button>`).join('')}
              </div>
            </div>` : ''}

            ${(descHtml || detail.descriptionText) ? `<div class="detail-section desc-section">
              <div class="detail-section-head">
                <h2>${icon('fileText', 16)}简介</h2>
                <div class="desc-head-tools">
                  <div class="desc-mode-seg" data-desc-mode hidden>
                    <button class="dm-btn active" data-desc-mode-btn="original">原文</button>
                    <button class="dm-btn" data-desc-mode-btn="translated">译文</button>
                    <button class="dm-btn" data-desc-mode-btn="compare">对照</button>
                  </div>
                  <button class="section-mini-btn desc-translate-btn" data-desc-translate>${icon('translate', 14)}AI 翻译</button>
                </div>
              </div>
              <div class="detail-desc ${descLong ? 'clamped' : ''}" data-desc>${descHtml || `<p>${esc(detail.descriptionText).replace(/\n\n/g, '</p><p>')}</p>`}</div>
              <div class="detail-desc desc-translated" data-desc-translated hidden></div>
              ${descLong ? `<button class="desc-toggle" data-desc-toggle>展开全部${icon('chevronDown', 14)}</button>` : ''}
            </div>` : ''}

            ${sources.length ? `<div class="detail-section">
              <div class="detail-section-head"><h2>${icon('link', 16)}来源</h2></div>
              <div class="source-list">${sources.map((u, i) => sourceRow(u, i)).join('')}</div>
            </div>` : ''}

            <div class="detail-section comments-section">
              <div class="detail-section-head">
                <h2>${icon('message', 16)}评论</h2>
                <span class="comment-count">${comments.length} 条</span>
              </div>
              ${comments.length ? `<div class="comment-list">
                ${comments.map((c, i) => `<div class="comment-item" style="animation-delay:${Math.min(i * 40, 200)}ms">
                  ${avatarTile(c.author, item.site, { cls: 'comment-avatar' })}
                  <div class="comment-main">
                    <div class="comment-head"><b>${esc(c.author?.name || '匿名')}</b><span>${fmtTime(c.createdAt)}</span></div>
                    <div class="comment-text">${esc(c.text)}</div>
                  </div>
                </div>`).join('')}
              </div>` : `<div class="comment-empty">${icon('message', 20)}<span>还没有评论，去原站留下第一条吧</span></div>`}
            </div>

            <div class="detail-footer-note">
              ${icon('shield', 14)} 内容来自 ${esc(s.name)}，版权归原作者所有
            </div>
          </div>
        </div>
      `;

      bind(item, images, isStory, isVideo);
      bindDescriptionLinks(el.querySelector('[data-desc]') || el, item.site);
      loadGalleryImageFull(el);
      applyDescTransUI();
      updateActionUI();
      if (blurred) el.querySelector('[data-reveal]')?.focus?.({ preventScroll: true });
      api.addHistory(item).catch(() => {});
    }

    /* ═══════════ 媒体区（图片 / 视频） ═══════════ */
    function galleryMarkup(item, images, blurred, isVideo) {
      return `
        <div class="detail-gallery ${blurred ? 'is-blurred' : ''}" data-gallery>
          <div class="gallery-bg" aria-hidden="true"><img src="${esc(refUrl(images[0], 'sample') || images[0].full)}" alt=""></div>
          <div class="gallery-track" data-track>
            ${images.map((img, i) => `
              <div class="gallery-page" data-page="${i}">
                <div class="zoom-layer img-ready" data-zoom="${i}">
                  <img class="gallery-img" src="${esc(refUrl(img, 'sample') || img.full)}" data-full="${esc(refUrl(img, 'full') || img.full)}" alt="${esc(item.title || '作品')} · 第 ${i + 1} 页" draggable="false" decoding="async">
                  ${isVideo && i === 0 ? `<span class="gallery-video-tag">${icon('play', 13)}视频</span>` : ''}
                </div>
              </div>`).join('')}
          </div>
          ${blurred ? `<button class="detail-veil" data-reveal>${icon('lock', 26)}<span>敏感内容 · 点击查看</span></button>` : ''}
          <button class="gallery-fullscreen" data-fullscreen aria-label="全屏查看">${icon('expand', 18)}</button>
          <div class="gallery-hud">
            <div class="gallery-counter"><b data-counter>1</b> / ${images.length}</div>
            ${images.length > 1 ? `<div class="gallery-dots" data-dots>${images.map((_, i) => `<button class="gallery-dot ${i === 0 ? 'active' : ''}" data-dot="${i}" aria-label="第 ${i + 1} 页"></button>`).join('')}</div>` : ''}
          </div>
          <div class="gallery-hint">${images.length > 1 ? `${icon('layers', 13)} 左右滑动翻页 · ` : ''}${icon('expand', 13)} 点击全屏 </div>
        </div>`;
    }

    function videoMarkup(item, img, blurred) {
      const ref = img || {};
      const src = refUrl(ref, 'full') || ref.full || item.url;
      const poster = item.preview || item.thumbnail || ref.sample || '';
      return `
        <div class="detail-media detail-video ${blurred ? 'is-blurred' : ''}" data-video-wrap>
          <video class="detail-video-el" controls playsinline preload="metadata"
            poster="${esc(poster)}" src="${esc(src)}" data-video></video>
          <div class="detail-video-error" data-video-error hidden>
            ${icon('alertCircle', 26)}<span>视频加载失败</span>
            <a class="btn btn-sm btn-glass" href="${esc(item.url || src)}" target="_blank" rel="noopener noreferrer">${icon('external', 15)}原站打开</a>
          </div>
          ${blurred ? `<button class="detail-veil" data-reveal>${icon('lock', 26)}<span>敏感内容 · 点击查看</span></button>` : ''}
          <span class="detail-video-badge">${icon('play', 12)}视频 · ${esc(site(item.site).name)}</span>
        </div>`;
    }

    /** 详情图：sample 先出，full 原图预加载后替换（保持流畅） */
    function loadGalleryImageFull(scope) {
      scope.querySelectorAll('.gallery-img[data-full]').forEach((img) => {
        const full = img.dataset.full;
        if (!full || full === img.src) return;
        const pre = new Image();
        pre.onload = () => { if (!destroyed && img.isConnected) img.src = full; };
        pre.src = full;
      });
    }

    /* ═══════════ 系列导航 / 来源 ═══════════ */
    function seriesMarkup(series, siteId) {
      if (!series) return '';
      const currentId = String(detail?.item?.id || '');
      const btn = (role, label, ic, target) => {
        const self = target && String(target.id) === currentId;
        const disabled = !target || self
          || (series.atFirst && (role === 'first' || role === 'prev'))
          || (series.atLast && (role === 'next' || role === 'last'));
        return `<button class="series-btn" ${disabled ? 'disabled' : ''} data-series="${role}" ${target && !disabled ? `data-target-site="${esc(target.site)}" data-target-id="${esc(target.id)}"` : ''}>
          ${icon(ic, 15)}<span>${label}</span>
        </button>`;
      };
      const pos = series.index ? `第 ${series.index}${series.total ? ` / ${series.total}` : ''} 篇` : '';
      return `<div class="series-bar">
        <div class="series-label">${icon('layers', 14)}系列${pos ? `<b>${esc(pos)}</b>` : ''}</div>
        <div class="series-actions">
          ${btn('first', '首篇', 'first', series.first)}
          ${btn('prev', '上一篇', 'back', series.prev)}
          ${btn('next', '下一篇', 'forward', series.next)}
          ${btn('last', '末篇', 'last', series.last)}
        </div>
      </div>`;
    }

    function sourceRow(url, i) {
      const internal = parsePostUrl(url);
      if (internal) {
        return `<a class="source-row internal" href="/?p=post&site=${esc(internal.site)}&id=${esc(internal.id)}" data-source-site="${esc(internal.site)}" data-source-id="${esc(internal.id)}">
          <span class="source-num">0${i + 1}</span>
          <span class="source-site">${esc(site(internal.site).name)}</span>
          <span class="grow ellipsis mono tiny">${esc(sourceLabel(url))} · #${esc(internal.id)}</span>
          ${icon('chevronRight', 15)}
        </a>`;
      }
      return `<a class="source-row" href="${esc(url)}" target="_blank" rel="noopener noreferrer">
        <span class="source-num">0${i + 1}</span>
        <span class="grow ellipsis mono tiny">${esc(sourceLabel(url) + ' · ' + url)}</span>
        ${icon('arrowUpRight', 15)}
      </a>`;
    }

    /* ═══════════ 交互绑定 ═══════════ */
    function bind(item, images, isStory, isVideo) {
      const gallery = el.querySelector('[data-gallery]');
      const track = gallery?.querySelector('[data-track]');

      // 翻页指示
      if (track) {
        const counter = gallery.querySelector('[data-counter]');
        const dots = [...gallery.querySelectorAll('[data-dot]')];
        galleryScrollHandler = () => {
          const i = clamp(Math.round(track.scrollLeft / Math.max(1, track.clientWidth)), 0, images.length - 1);
          currentIndex = i;
          if (counter) counter.textContent = String(i + 1);
          dots.forEach((d, di) => d.classList.toggle('active', di === i));
        };
        track.addEventListener('scroll', galleryScrollHandler, { passive: true });
        dots.forEach((d) => d.addEventListener('click', () => {
          track.scrollTo({ left: Number(d.dataset.dot) * track.clientWidth, behavior: 'smooth' });
        }));
        // 点击图片 → 全屏 viewer（点击全屏按钮同效）
        gallery.querySelectorAll('.gallery-page .gallery-img').forEach((img, i) => {
          img.addEventListener('click', () => openViewer({ images, index: i, title: item.title || '', siteId: item.site, itemId: item.id }));
        });
        gallery.querySelector('[data-fullscreen]')?.addEventListener('click', () => {
          openViewer({ images, index: currentIndex, title: item.title || '', siteId: item.site, itemId: item.id });
        });
      }

      // NSFW 揭示
      el.querySelector('[data-reveal]')?.addEventListener('click', () => {
        el.querySelector('[data-gallery]')?.classList.remove('is-blurred');
        el.querySelector('[data-video-wrap]')?.classList.remove('is-blurred');
        el.querySelector('[data-reveal]')?.remove();
        vibrate(8);
      });

      // 视频错误态
      const video = el.querySelector('[data-video]');
      video?.addEventListener('error', () => {
        el.querySelector('[data-video-error]')?.removeAttribute('hidden');
        video.classList.add('failed');
      });
      video?.addEventListener('click', (e) => e.stopPropagation());

      // 收藏（站内 + 本地联动）
      el.querySelector('[data-fav]')?.addEventListener('click', async () => {
        const btn = el.querySelector('[data-fav]');
        const canSiteFav = actionState?.canFav;
        try {
          if (canSiteFav) {
            const wantAdd = !actionState.faved;
            const resp = await api.interact({ site: item.site, id: item.id, action: wantAdd ? 'fav_add' : 'fav_remove' });
            if (resp?.ok && resp.state) { actionState = resp.state; applyActionCounts(resp.state); }
            else { toast(resp?.message || '操作失败', { type: 'error' }); maybePromptLogin(resp?.message); return; }
            // 同步本地收藏
            const local = isFav(item.site, item.id);
            if (wantAdd !== local) await toggleFavorite(item);
            toast(wantAdd ? '已收藏（站内）' : '已取消收藏（站内）', { type: 'success', duration: 1500 });
          } else {
            const added = await toggleFavorite(item);
            toast(added ? '已加入本地收藏' : '已取消收藏', { type: 'success', duration: 1400 });
          }
          updateActionUI();
          heartbeat(el.querySelector('[data-fav] .da-icon'));
          if (!isFav(item.site, item.id) && !actionState?.faved) {
            // no-op
          } else burstAt(el.querySelector('[data-fav]'), { count: 12, kind: 'heart', color: '#f472b6' });
        } catch (e) {
          toast(e.message || '操作失败', { type: 'error' });
          maybePromptLogin(e.message);
        }
      });

      // 投票
      el.querySelectorAll('[data-vote]').forEach((btn) => btn.addEventListener('click', async () => {
        if (!actionState?.canVote) return;
        const dir = btn.dataset.vote;
        const wantVote = dir === 'up' ? (actionState.vote === 1 ? 'unvote' : 'vote_up') : (actionState.vote === -1 ? 'unvote' : 'vote_down');
        if (dir === 'down' && !actionState.canVoteDown) { toast('该站不支持踩', { type: 'info' }); return; }
        btn.classList.add('loading');
        try {
          const resp = await api.interact({ site: item.site, id: item.id, action: wantVote });
          if (resp?.ok && resp.state) {
            actionState = resp.state;
            applyActionCounts(resp.state);
            updateActionUI();
            vibrate(6);
            toast(wantVote === 'unvote' ? '已取消投票' : wantVote === 'vote_up' ? '已点赞' : '已点踩', { type: 'success', duration: 1200 });
          } else {
            toast(resp?.message || '投票失败', { type: 'error' });
            maybePromptLogin(resp?.message);
          }
        } catch (e) {
          toast(e.message || '投票失败', { type: 'error' });
          maybePromptLogin(e.message);
        } finally { btn.classList.remove('loading'); }
      }));

      // 下载
      el.querySelector('[data-download]')?.addEventListener('click', async () => {
        const img = images[currentIndex] || images[0];
        const url = refUrl(img, 'full') || img.full;
        const suffix = images.length > 1 ? `-p${currentIndex + 1}` : '';
        const filename = `${item.site}-${item.id}${suffix}.jpg`;
        vibrate(8);
        if (native.saveImage(url, filename)) { toast('已保存到相册 Pictures/FurHub', { type: 'success' }); return; }
        const close = toast('正在准备原图…', { type: 'loading', duration: 0 });
        try {
          const res = await fetch(url);
          if (!res.ok) throw new Error('下载失败');
          const blob = await res.blob();
          const a = document.createElement('a');
          a.href = URL.createObjectURL(blob);
          const ext = blob.type.includes('svg') ? 'svg' : blob.type.includes('png') ? 'png' : blob.type.includes('webm') ? 'webm' : blob.type.includes('mp4') ? 'mp4' : 'jpg';
          a.download = `furhub-${item.site}-${item.id}${suffix}.${ext}`;
          document.body.appendChild(a); a.click(); a.remove();
          setTimeout(() => URL.revokeObjectURL(a.href), 4000);
          close();
          toast('原图已保存', { type: 'success' });
        } catch {
          close();
          toast('下载失败，已打开原图地址', { type: 'error' });
          window.open(url, '_blank');
        }
      });

      // 分享
      el.querySelector('[data-share]')?.addEventListener('click', async () => {
        const shareData = { title: item.title || 'FurHub 作品', text: `${item.title || '作品'} · ${site(item.site).name}`, url: item.url || location.href };
        try {
          if (navigator.share) { await navigator.share(shareData); return; }
          await navigator.clipboard.writeText(shareData.url);
          toast('链接已复制', { type: 'success' });
        } catch (e) { if (e?.name !== 'AbortError') toast('分享失败', { type: 'error' }); }
      });

      // 标签
      el.querySelectorAll('[data-tag]').forEach((b) => b.addEventListener('click', () => go('search', { q: b.dataset.tag })));
      el.querySelector('[data-tag-more]')?.addEventListener('click', () => {
        actionSheet({ title: '标签操作', actions: (item.tags || []).slice(0, 12).map((t) => ({ label: `搜索 #${t}`, icon: 'search', onTap: () => go('search', { q: t }) })) });
      });

      // 系列导航
      el.querySelectorAll('[data-series]').forEach((b) => b.addEventListener('click', () => {
        if (b.disabled) return;
        go('post', { site: b.dataset.targetSite, id: b.dataset.targetId });
      }));

      // 来源站内跳转
      el.querySelectorAll('[data-source-site]').forEach((a) => a.addEventListener('click', (e) => {
        e.preventDefault();
        go('post', { site: a.dataset.sourceSite, id: a.dataset.sourceId });
      }));

      // 简介展开
      const desc = el.querySelector('[data-desc]');
      el.querySelector('[data-desc-toggle]')?.addEventListener('click', (e) => {
        const on = desc.classList.toggle('clamped');
        e.currentTarget.innerHTML = on ? `展开全部${icon('chevronDown', 14)}` : `收起${icon('chevronUp', 14)}`;
      });

      // 简介翻译
      el.querySelector('[data-desc-translate]')?.addEventListener('click', openDescTranslate);
      el.querySelectorAll('[data-desc-mode-btn]').forEach((b) => b.addEventListener('click', () => {
        if (!descTrans.text && b.dataset.descModeBtn !== 'original') return;
        descTrans.mode = b.dataset.descModeBtn;
        applyDescTransUI();
      }));

      // 阅读器
      el.querySelector('[data-open-novel]')?.addEventListener('click', () => go('novel', { site: item.site, id: item.id }));

      // 去登录
      el.querySelector('[data-login]')?.addEventListener('click', () => go('settings', { section: 'sites', site: item.site }));

      // 视频/其他
      if (isVideo && video) video.load?.();
    }

    /* ═══════════ 站内互动 UI ═══════════ */
    function applyActionCounts(st) {
      if (!st) return;
      const item = detail?.item || {};
      const scoreEl = el.querySelector('[data-score]');
      const statScore = el.querySelector('[data-stat="score"] b');
      const statFav = el.querySelector('[data-stat="fav"] b');
      if (st.score != null) {
        if (scoreEl) scoreEl.textContent = fmtNum(st.score);
        if (statScore) statScore.textContent = fmtNum(st.score);
        item.score = st.score;
      }
      if (st.favoriteCount != null) {
        if (statFav) statFav.textContent = fmtNum(st.favoriteCount);
        item.favCount = st.favoriteCount;
      }
    }

    function updateActionUI() {
      if (!el.isConnected) return;
      const item = detail?.item || {};
      const fav = isFav(item.site, item.id);
      const siteFaved = actionState?.faved;
      const isOn = actionState?.canFav ? !!siteFaved : fav;
      const favBtn = el.querySelector('[data-fav]');
      if (favBtn) {
        favBtn.classList.toggle('on', !!isOn);
        favBtn.setAttribute('aria-pressed', String(!!isOn));
        favBtn.querySelector('.da-icon').innerHTML = icon(isOn ? 'heartFill' : 'heart', 21);
        favBtn.querySelector('.da-label').textContent = isOn ? '已收藏' : '收藏';
      }
      const voteGroup = el.querySelector('[data-vote-group]');
      const hint = el.querySelector('[data-action-hint]');
      const siteActions = el.querySelector('[data-site-actions]');
      if (actionState && (actionState.canVote || actionState.canVoteDown)) {
        siteActions?.removeAttribute('hidden');
        voteGroup?.removeAttribute('hidden');
        el.querySelector('[data-vote="up"]')?.classList.toggle('active', actionState.vote === 1);
        el.querySelector('[data-vote="down"]')?.classList.toggle('active', actionState.vote === -1);
        const downBtn = el.querySelector('[data-vote="down"]');
        if (downBtn) downBtn.style.display = actionState.canVoteDown ? '' : 'none';
        applyActionCounts(actionState);
      } else if (actionLoaded && actionState == null) {
        // 站点未实现/未登录 → 隐藏站内按钮，保留本地收藏
        if (siteActions) siteActions.setAttribute('hidden', '');
      } else if (actionLoaded && actionState && !actionState.canVote && !actionState.canFav) {
        siteActions?.removeAttribute('hidden');
        hint?.removeAttribute('hidden');
      }
      // 站内收藏状态变化后同步本地收藏（仅当站点支持）
      if (actionState?.canFav && actionState.faved && !fav) toggleFavorite(item).catch(() => {});
    }

    function maybePromptLogin(message) {
      if (!message) return;
      if (!/登录|login|auth|unauthor/i.test(message)) return;
      actionSheet({
        title: '需要登录',
        actions: [
          { label: '去设置里登录 / 网页验证', icon: 'key', onTap: () => go('settings', { section: 'sites', site: detail?.item?.site }) },
        ],
      });
    }

    /* ═══════════ 简介 AI 翻译 ═══════════ */
    function openDescTranslate() {
      const text = detail?.descriptionText || '';
      if (!text) { toast('这篇作品没有可翻译的简介文本', { type: 'info' }); return; }
      const providers = (state.config.aiProviders || []).filter((p) => p.apiKey);
      if (!providers.length) {
        toast('请先在设置中配置 AI 厂商', { type: 'info' });
        setTimeout(() => go('settings', { section: 'ai' }), 600);
        return;
      }
      const activeId = state.config.activeProviderId || providers[0].id;
      const body = document.createElement('div');
      body.className = 'trans-sheet';
      body.innerHTML = `
        <div class="trans-provider-list">
          ${providers.map((p) => `<button class="trans-provider ${p.id === activeId ? 'active' : ''}" data-desc-provider="${esc(p.id)}">
            <span class="tp-radio">${p.id === activeId ? '<i></i>' : ''}</span>
            <span class="grow"><b>${esc(p.name)}</b><span class="tp-model">${esc(p.model || '')}</span></span>
            <span class="tp-state on">已配置</span>
          </button>`).join('')}
        </div>
        <div class="trans-hint">${icon('info', 14)} 简介将按 ${'约 3~6'} 批翻译，结果缓存在本机；仅翻译简介文本，不影响评论。</div>`;
      const foot = document.createElement('div');
      foot.className = 'sheet-actions';
      foot.innerHTML = `<button class="btn btn-ghost grow" data-cancel>取消</button><button class="btn btn-primary grow" data-start>${icon('translate', 16)}开始翻译</button>`;
      const sheet = openSheet({ title: 'AI 翻译简介', sub: `${esc(detail.item.title || '')} · ${fmtNum(text.length)} 字`, body, foot });
      let providerId = activeId;
      body.querySelectorAll('[data-desc-provider]').forEach((b) => b.addEventListener('click', () => {
        providerId = b.dataset.descProvider;
        body.querySelectorAll('[data-desc-provider]').forEach((x) => {
          x.classList.toggle('active', x === b);
          x.querySelector('.tp-radio').innerHTML = x === b ? '<i></i>' : '';
        });
      }));
      foot.querySelector('[data-cancel]').addEventListener('click', () => sheet.close());
      foot.querySelector('[data-start]').addEventListener('click', () => {
        sheet.close();
        startDescTranslate(providerId);
      });
    }

    async function startDescTranslate(providerId) {
      const item = detail.item;
      const text = detail.descriptionText || '';
      const paragraphs = text.split(/\n\s*\n/).map((p) => p.trim()).filter(Boolean);
      const batches = [];
      let cur = [], chars = 0;
      for (const p of paragraphs) {
        if (cur.length && chars + p.length > 1400) { batches.push(cur); cur = []; chars = 0; }
        cur.push(p); chars += p.length;
      }
      if (cur.length) batches.push(cur);
      descTrans = { mode: 'translated', text: '', loading: true, providerId };
      const btn = el.querySelector('[data-desc-translate]');
      const btnHTML = btn.innerHTML;
      btn.classList.add('loading');
      const closeToast = toast('正在翻译简介…', { type: 'loading', duration: 0 });
      applyDescTransUI();
      const parts = [];
      try {
        for (let i = 0; i < batches.length; i++) {
          const resp = await api.translate({ texts: batches[i], target: state.config.targetLang || 'zh-CN', providerId });
          const arr = resp.translations || [];
          parts.push(...arr);
          descTrans.text = parts.join('\n\n');
          btn.textContent = `翻译中 ${i + 1}/${batches.length}`;
          applyDescTransUI();
        }
        descTrans.loading = false;
        ls.set(`descTrans.${item.site}:${item.id}`, { text: descTrans.text, providerId, updatedAt: Date.now() });
        toast('简介翻译完成', { type: 'success' });
      } catch (e) {
        descTrans.loading = false;
        toast(e.message || '翻译失败', { type: 'error' });
      } finally {
        closeToast();
        btn.classList.remove('loading');
        btn.innerHTML = btnHTML;
        applyDescTransUI();
      }
    }

    function applyDescTransUI() {
      const translatedEl = el.querySelector('[data-desc-translated]');
      const descEl = el.querySelector('[data-desc]');
      const modeSeg = el.querySelector('[data-desc-mode]');
      const toggle = el.querySelector('[data-desc-toggle]');
      const hasTrans = !!descTrans.text;
      if (modeSeg) modeSeg.hidden = !hasTrans && !descTrans.loading;
      if (translatedEl) {
        if (descTrans.loading && !hasTrans) {
          translatedEl.innerHTML = `<span class="desc-trans-loading"><span class="loader-ring"></span>AI 正在翻译简介…</span>`;
          translatedEl.hidden = descTrans.mode === 'original';
        } else {
          translatedEl.innerHTML = (descTrans.text || '').split(/\n\s*\n/).filter(Boolean).map((p) => `<p>${esc(p)}</p>`).join('');
          translatedEl.hidden = descTrans.mode === 'original' || !hasTrans;
        }
      }
      if (descEl) descEl.hidden = descTrans.mode === 'translated';
      if (toggle) toggle.hidden = descTrans.mode === 'translated';
      el.querySelectorAll('[data-desc-mode-btn]').forEach((b) => {
        b.classList.toggle('active', b.dataset.descModeBtn === descTrans.mode);
        b.disabled = !hasTrans && b.dataset.descModeBtn !== 'original';
      });
    }

    return el;
  },
};
