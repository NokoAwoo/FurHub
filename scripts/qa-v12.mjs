#!/usr/bin/env node
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

// v1.2 后端回归：站内互动接口、视频 Range、Inkbunny 登录错误提示、小说接口。
const BASE = process.argv[2] || "http://127.0.0.1:8787";
let pass = 0, fail = 0;
const ok = (n, c, d = "") => { console.log(`${c ? "PASS" : "FAIL"}  ${n}  ${d}`); c ? pass++ : fail++; };
const j = async (p, o = {}) => {
  const r = await fetch(BASE + p, o); const t = await r.text();
  let d = null; try { d = JSON.parse(t); } catch {}
  return { status: r.status, d, t, headers: r.headers };
};
const post = (p, body) => j(p, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });

async function main() {
  ok("ping", (await j("/api/ping")).status === 200);

  // 1) 视频 Range（e621 视频详情 → /img 带 Range）
  let f = await j("/api/feed?site=e621&mode=new&page=1&limit=40");
  let items = f.d?.sections?.[0]?.items || [];
  const vid = items.find(i => i.kind === "video");
  if (vid) {
    const d = await j("/api/post?site=e621&id=" + vid.id);
    const full = d.d?.detail?.images?.[0]?.full;
    ok("video detail", !!full, full?.slice(0, 50));
    if (full) {
      const r = await fetch(BASE + full, { headers: { Range: "bytes=0-1023" } });
      const buf = await r.arrayBuffer();
      ok("video range 206", r.status === 206 && buf.byteLength === 1024,
        `${r.status} ${buf.byteLength}B ${r.headers.get("content-range")}`);
    }
  } else ok("video sample", true, "本页无视频，跳过");

  // 2) action 接口：未登录时各站返回 state 为 null 或 canXxx=false，不应 5xx
  const sites = (await j("/api/sites")).d?.sites || [];
  for (const s of sites) {
    const r = await j(`/api/action?site=${s.id}&id=1`);
    ok(`action state ${s.id}`, r.status === 200, r.status + " " + (r.d?.state ? JSON.stringify(r.d.state).slice(0, 80) : "null"));
  }
  // 不支持时 POST 返回结构化 {ok:false}
  let r = await post("/api/action", { site: "pixiv", id: "1", action: "fav_add" });
  ok("action unsupported structured", r.status === 200 && typeof r.d?.ok === "boolean", JSON.stringify(r.d).slice(0, 120));

  // 3) Inkbunny 错误登录：应返回 false 且 message 说明（API Access / 凭据）
  r = await post("/api/auth/login", { site: "inkbunny", username: "furhub_test_nonexist", password: "wrongpass" });
  const msg = r.d?.message || "";
  ok("inkbunny bad-login message", r.d?.ok === false && msg.length > 0, msg.slice(0, 120));
  ok("inkbunny mentions API access", /API Access|Invalid login|账号设置/i.test(msg), msg.slice(0, 120));

  // 4) 小说端点
  for (const site of ["pixiv", "inkbunny", "sofurry"]) {
    const nv = await j(`/api/novels?site=${site}&page=1`);
    const sec = nv.d?.sections?.[0];
    ok(`novels ${site}`, nv.status === 200 && !sec?.error, `items=${sec?.items?.length} err=${(sec?.error || "").slice(0, 60)}`);
    const nid = sec?.items?.[0]?.id;
    if (nid) {
      const nd = await j(`/api/novel?site=${site}&id=${nid}`);
      ok(`novel detail ${site}`, nd.status === 200 && (nd.d?.novel?.content || "").length > 50, `len=${(nd.d?.novel?.content || "").length}`);
    }
  }

  // 5) 关注流分数：null 允许，但不该出现全 0（检查有登录态时才能验证，这里只示意结构）
  ok("following endpoint", (await j("/api/following?page=1")).status === 200);

  console.log(`\n===== PASS ${pass} / FAIL ${fail} =====`);
  if (fail) process.exitCode = 1;
}
main().catch(e => { console.error("CRASH", e); process.exit(2); });
