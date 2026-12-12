// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

/* series.js — 来源站内解析 / FA 系列导航链 / 简介内链拦截 */
import { go } from './router.js';

const HOST_TO_SITE = [
  [/furaffinity\.net$/i, 'furaffinity'],
  [/(^|\.)e621\.net$/i, 'e621'],
  [/(^|\.)e926\.net$/i, 'e621'],
  [/pixiv\.net$/i, 'pixiv'],
  [/inkbunny\.net$/i, 'inkbunny'],
  [/sofurry\.com$/i, 'sofurry'],
  [/furbooru\.org$/i, 'furbooru'],
  [/rule34\.xxx$/i, 'rule34'],
];

/** 支持的站点域名 → siteId */
export function siteOfHost(host) {
  const h = String(host || '').toLowerCase();
  for (const [re, site] of HOST_TO_SITE) if (re.test(h)) return site;
  return null;
}

/** 解析作品 URL：返回 {site, id} 或 null */
export function parsePostUrl(raw) {
  if (!raw) return null;
  let u;
  try { u = new URL(raw, 'https://furaffinity.net'); } catch { return null; }
  const site = siteOfHost(u.hostname);
  if (!site) return null;
  const p = u.pathname;
  const patterns = {
    furaffinity: [/^\/view\/(\d+)/i],
    e621: [/^\/posts\/(\d+)/i, /^\/post\/(?:show|view)\/(\d+)/i],
    pixiv: [/^\/artworks\/(\d+)/i, /^\/i\/(\d+)/i, /^\/member_illust\.php$/i],
    inkbunny: [/^\/submission\/view\/(\d+)/i, /^\/submission\/(\d+)/i],
    sofurry: [/^\/s\/([A-Za-z0-9_-]+)/i, /^\/story\/([A-Za-z0-9_-]+)/i, /^\/view\/([A-Za-z0-9_-]+)/i],
    furbooru: [/^\/images\/(\d+)/i, /^\/image\/(\d+)/i],
    rule34: [/^\/index\.php$/i, /^\/post\/(\d+)/i],
  };
  const list = patterns[site] || [];
  for (const re of list) {
    const m = re.exec(p);
    if (m && m[1]) return { site, id: m[1] };
  }
  // 查询参数式（rule34: page=post&s=view&id=123 / pixiv: illust_id=）
  const qid = u.searchParams.get('id') || u.searchParams.get('illust_id') || u.searchParams.get('pid');
  if (qid && /^\d+$/.test(qid)) return { site, id: qid };
  if (site === 'pixiv') {
    const m = /illust_id=(\d+)/.exec(u.search);
    if (m) return { site, id: m[1] };
  }
  return null;
}

/** 同站作品链接（用于简介内链拦截 / 系列链） */
export function sameSitePostUrl(href, baseSite) {
  const parsed = parsePostUrl(href);
  if (!parsed) return null;
  if (baseSite && parsed.site !== baseSite) return null;
  return parsed;
}

export function sourceLabel(url) {
  try { return new URL(url).hostname.replace(/^www\./i, ''); } catch { return url; }
}

const NORM = (s) => String(s || '').replace(/\s+/g, ' ').trim();

const FIRST_RE = /^(first(\s*(page|part|post))?|首篇|第一篇|第一章|开头|最前)\b/i;
const PREV_RE = /(previous|prev\b|back\b|上一篇|前一篇|上一页|上页)/i;
const NEXT_RE = /(next\b|下一篇|后一篇|下一页|下页)/i;
const LAST_RE = /^(last(\s*(page|part|post))?|end\b|末篇|最后一篇|结尾|最后)\b/i;

/**
 * 从简介 HTML 中提取 FA 系列导航链。
 * @returns {{first?:{site,id},prev?:{site,id},next?:{site,id},last?:{site,id},index?:number,total?:number}|null}
 */
export function extractSeries(descriptionHtml, baseSite, currentId, descriptionText = '') {
  if (!descriptionHtml) return null;
  let doc;
  try { doc = new DOMParser().parseFromString(String(descriptionHtml), 'text/html'); } catch { return null; }
  const series = {};
  let found = false;
  const anchors = [...doc.querySelectorAll('a[href]')];
  for (const a of anchors) {
    const target = sameSitePostUrl(a.getAttribute('href'), baseSite);
    if (!target) continue;
    const text = NORM(a.textContent);
    const title = NORM(a.getAttribute('title'));
    const merged = `${text} ${title}`.trim();
    if (!merged) continue;
    const role = FIRST_RE.test(merged) ? 'first'
      : LAST_RE.test(merged) ? 'last'
      : NEXT_RE.test(merged) ? 'next'
      : PREV_RE.test(merged) ? 'prev' : null;
    if (!role) continue;
    if (!series[role]) series[role] = target;
    found = true;
  }
  if (!found) return null;
  // 位置推断：FIRST 指向自己 = 第一篇；LAST 指向自己 = 最后一篇
  if (series.first?.id === String(currentId)) series.index = 1;
  if (series.last?.id === String(currentId)) series.index = series.index && series.total ? series.total : series.index;
  // 简介文本里的 1/12、Page 1 of 12 等提示
  const text = String(descriptionText || doc.body.textContent || '');
  const m = /(?:page|part|chapter|第)?\s*(\d{1,3})\s*(?:\/|of|共)\s*(\d{1,3})/i.exec(text.replace(/\n/g, ' '));
  if (m) {
    const idx = Number(m[1]), total = Number(m[2]);
    if (idx >= 1 && total >= idx && total < 500) { series.index = idx; series.total = total; }
  }
  if (series.index === 1) series.atFirst = true;
  if (series.total && series.index === series.total) series.atLast = true;
  if (!series.first && !series.last && !series.prev && !series.next) return null;
  return series;
}

/** 简介内链点击拦截：同站作品链接走站内路由 */
export function bindDescriptionLinks(root, baseSite) {
  root.querySelectorAll('a[href]').forEach((a) => {
    const target = sameSitePostUrl(a.getAttribute('href'), baseSite);
    if (!target) return;
    a.classList.add('desc-internal-link');
    a.addEventListener('click', (e) => {
      e.preventDefault();
      go('post', { site: target.site, id: target.id });
    });
  });
}
