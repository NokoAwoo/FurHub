#!/usr/bin/env node
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

// API 冒烟测试：node scripts/smoke.mjs [baseUrl]
// 默认 http://127.0.0.1:8787（dev server）。会真实请求各站点，注意限流。
const BASE = process.argv[2] || "http://127.0.0.1:8787";
const sites = ["e621", "furaffinity", "furbooru", "pixiv", "inkbunny", "sofurry"];
let pass = 0, fail = 0;
const rows = [];

async function j(path, opts = {}) {
  const started = Date.now();
  const res = await fetch(BASE + path, opts);
  const ms = Date.now() - started;
  const text = await res.text();
  let data = null;
  try { data = JSON.parse(text); } catch { }
  return { status: res.status, ms, data, text };
}

function report(name, ok, detail) {
  rows.push({ name, ok, detail });
  if (ok) pass++; else fail++;
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}  ${detail}`);
}

async function main() {
  let r = await j("/api/ping");
  report("ping", r.status === 200 && r.data?.ok, `${r.status} ${r.ms}ms v=${r.data?.version}`);

  r = await j("/api/sites");
  const siteInfos = r.data?.sites || [];
  const siteIds = siteInfos.map(s => s.id);
  const capsOf = Object.fromEntries(siteInfos.map(s => [s.id, s.caps || []]));
  report("sites", r.status === 200 && siteIds.length >= 5, `${siteIds.join(",")}`);

  for (const site of sites) {
    for (const mode of ["new", "hot", "top"]) {
      const supported = (capsOf[site] || []).includes(mode.toUpperCase());
      if (!supported) { report(`feed ${site}/${mode}`, true, `skipped (no cap)`); continue; }
      r = await j(`/api/feed?site=${site}&mode=${mode}&period=week&page=1&limit=12`);
      const sec = r.data?.sections?.[0];
      const ok = r.status === 200 && !!sec && ((sec.items?.length > 0) || !!sec.error);
      report(`feed ${site}/${mode}`, ok, `${r.ms}ms items=${sec?.items?.length ?? "?"} ${sec?.error ? "ERR:" + String(sec.error).slice(0, 80) : ""}`);
      await new Promise(res => setTimeout(res, 150));
    }
  }

  r = await j("/api/feed?site=all&mode=new&period=day&page=1&limit=10");
  report("feed all/new", r.status === 200 && (r.data?.sections?.length || 0) > 0,
    `sections=${r.data?.sections?.length} ${(r.data?.sections || []).map(s => s.site + ":" + (s.items?.length ?? 0) + (s.error ? "(E)" : "")).join(" ")}`);

  r = await j("/api/search?q=wolf&sites=all&order=relevance&page=1&limit=8");
  report("search all/wolf", r.status === 200 && (r.data?.sections?.length || 0) > 0,
    `${r.data?.sections?.length} sections ${(r.data?.sections || []).map(s => s.site + ":" + (s.items?.length ?? 0) + (s.error ? "(E)" : "")).join(" ")}`);

  // 取一个 e621 作品做详情
  r = await j("/api/feed?site=e621&mode=new&page=1&limit=3");
  const first = r.data?.sections?.[0]?.items?.[0];
  if (first) {
    const d = await j(`/api/post?site=e621&id=${first.id}`);
    report("post e621", d.status === 200 && !!d.data?.detail?.item?.id,
      `${d.ms}ms images=${d.data?.detail?.images?.length ?? 0} desc=${(d.data?.detail?.descriptionText || "").length}ch`);
    if (first.preview) {
      const imgStart = Date.now();
      const img = await fetch(BASE + first.preview);
      const buf = await img.arrayBuffer();
      report("image proxy", img.status === 200 && buf.byteLength > 1000, `${Date.now() - imgStart}ms ${(buf.byteLength / 1024).toFixed(0)}KB ${img.headers.get("content-type")}`);
    }
  } else report("post e621", false, "无 e621 数据");

  r = await j("/api/search?q=miku&sites=pixiv&order=popular&page=1&limit=6");
  const pv = r.data?.sections?.[0]?.items?.[0];
  report("pixiv search", r.status === 200 && !!pv, `${pv?.id || "-"} ${pv?.title || ""}`);
  if (pv) {
    const d = await j(`/api/post?site=pixiv&id=${pv.id}`);
    report("pixiv detail", d.status === 200 && !!d.data?.detail, `images=${d.data?.detail?.images?.length ?? 0}`);
  }

  r = await j("/api/novels?site=all&page=1");
  const novels = (r.data?.sections || []).flatMap(s => s.items || []);
  report("novels", novels.length > 0, `total=${novels.length}`);

  r = await j("/api/tags?site=e621&q=wolf");
  report("tags e621", r.status === 200 && (r.data?.tags?.length || 0) > 0, `tags=${r.data?.tags?.length}`);

  r = await j("/api/translate/providers");
  report("translate providers", r.status === 200, `n=${r.data?.providers?.length}`);

  console.log("\n========================================");
  console.log(`PASS ${pass}  FAIL ${fail}`);
  if (fail > 0) process.exitCode = 1;
}

main().catch(e => { console.error("SMOKE CRASH", e); process.exit(2); });
