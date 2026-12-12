#!/usr/bin/env node
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

// v1.1 回归验证：登录态保留、兽圈过滤、Rule34 入口。需先启动 dev server（scripts/dev.sh 或 installDist 产物）。
const BASE = process.argv[2] || "http://127.0.0.1:8787";
let pass = 0, fail = 0;
const ok = (name, cond, detail = "") => {
  console.log(`${cond ? "PASS" : "FAIL"}  ${name}  ${detail}`);
  cond ? pass++ : fail++;
};
const j = async (path, opts = {}) => {
  const r = await fetch(BASE + path, opts);
  const t = await r.text();
  let d = null; try { d = JSON.parse(t); } catch {}
  return { status: r.status, d, t };
};
const jsonHeaders = { "content-type": "application/json" };

async function main() {
  // 0. 清理 auth
  await j("/api/auth/logout?site=furaffinity");
  let cfg = (await j("/api/config")).d.config;
  ok("config has furryOnly", typeof cfg.furryOnly === "boolean", `furryOnly=${cfg.furryOnly}`);

  // 1. 模拟网页验证写入 FA 登录态
  let r = await j("/api/auth/cookie", { method: "POST", headers: jsonHeaders, body: JSON.stringify({
    site: "furaffinity",
    cookie: "a=test-a-cookie; b=test-b-cookie; cf_clearance=test-clearance",
    extra: { ua: "Mozilla/5.0 TestWebView", ch_ua: '"Chromium";v="131"', ch_mobile: "?1", ch_platform: '"Android"' },
    displayName: "网页验证",
  })});
  // 假 Cookie 的在线校验会失败（ok=false），但登录态必须已保存 —— 以 auth/status 为准
  ok("save FA cookie", r.status === 200 && (r.d?.ok === true || /校验/.test(r.d?.message || "")), JSON.stringify(r.d).slice(0, 120));
  r = await j("/api/auth/status");
  ok("auth status logged in", r.d?.sites?.furaffinity?.loggedIn === true, JSON.stringify(r.d?.sites?.furaffinity));

  // 2. 前端用「启动时旧缓存」(auth 为空) PUT 整个 config —— 不得覆盖登录态
  cfg = (await j("/api/config")).d.config;
  const stale = JSON.parse(JSON.stringify(cfg));
  stale.auth = {};
  stale.theme = "light";
  r = await j("/api/config", { method: "PUT", headers: jsonHeaders, body: JSON.stringify(stale) });
  ok("stale PUT keeps auth", !!r.d?.config?.auth?.furaffinity, `theme=${r.d?.config?.theme} authKeys=${Object.keys(r.d?.config?.auth || {})}`);
  r = await j("/api/auth/status");
  ok("auth survives stale PUT", r.d?.sites?.furaffinity?.loggedIn === true);
  // 恢复主题
  cfg = (await j("/api/config")).d.config;
  cfg.theme = "dark";
  await j("/api/config", { method: "PUT", headers: jsonHeaders, body: JSON.stringify(cfg) });
  await j("/api/auth/logout?site=furaffinity");

  // 3. 兽圈过滤：pixiv（通用站点）在 furryOnly=true 时结果应全是兽圈标签
  cfg = (await j("/api/config")).d.config;
  cfg.furryOnly = true;
  await j("/api/config", { method: "PUT", headers: jsonHeaders, body: JSON.stringify(cfg) });
  const FURRY = ["ケモノ", "けもの", "獣人", "獸人", "兽人", "furry", "anthro", "kemono", "scalie", "feral", "オスケモ", "ケモミミ", "獣耳", "pokemon", "digimon", "mlp", "sonic", "zootopia", "beastars", "animal crossing", "けものフレンズ"];
  const hasFurry = (tags = []) => tags.some(t => { const c = String(t).toLowerCase().replace(/_/g, " "); return FURRY.some(f => c.includes(String(f).toLowerCase())); });
  r = await j("/api/feed?site=pixiv&mode=new&page=1&limit=20");
  let items = r.d?.sections?.[0]?.items || [];
  ok("pixiv feed non-empty", items.length > 0, `items=${items.length} err=${r.d?.sections?.[0]?.error || ""}`);
  const pvBad = items.filter(i => i.tags?.length && !hasFurry(i.tags));
  ok("pixiv feed furry-filtered", pvBad.length === 0, `bad=${pvBad.length} sample=${JSON.stringify(pvBad[0]?.tags?.slice(0, 6))}`);
  r = await j("/api/search?q=wolf&sites=pixiv&page=1&limit=20");
  items = r.d?.sections?.[0]?.items || [];
  ok("pixiv search furry-filtered", items.filter(i => i.tags?.length && !hasFurry(i.tags)).length === 0, `items=${items.length}`);

  // 4. 非通用站点不受兽圈过滤影响（e621）
  r = await j("/api/feed?site=e621&mode=new&page=1&limit=10");
  ok("e621 unaffected", (r.d?.sections?.[0]?.items?.length || 0) > 0, `items=${r.d?.sections?.[0]?.items?.length}`);

  // 5. Rule 34 已注册、无 Key 时给出引导文案
  const sites = (await j("/api/sites")).d.sites || [];
  ok("rule34 registered", sites.some(s => s.id === "rule34"), sites.map(s => s.id).join(","));
  r = await j("/api/feed?site=rule34&mode=new&page=1&limit=5");
  const errText = r.d?.sections?.[0]?.error || "";
  ok("rule34 need-key error", /key|API|密钥/i.test(errText), errText.slice(0, 100));

  console.log(`\n===== PASS ${pass} / FAIL ${fail} =====`);
  if (fail) process.exitCode = 1;
}
main().catch(e => { console.error("CRASH", e); process.exit(2); });
