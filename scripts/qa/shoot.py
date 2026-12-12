#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

"""FurHub UI 截图/自检脚本。
用法: python3 scripts/qa/shoot.py [baseUrl] [outDir] [route1 route2 ...]
默认 baseUrl=http://127.0.0.1:8788。会按路由截图并收集 console 错误/请求失败。
"""
import sys, json, re, pathlib
from playwright.sync_api import sync_playwright

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8788"
OUT = pathlib.Path(sys.argv[2] if len(sys.argv) > 2 else "qa-shots")
ROUTES = sys.argv[3:] or ["/", "/search", "/following", "/novels", "/me", "/settings"]
OUT.mkdir(parents=True, exist_ok=True)

report = []
with sync_playwright() as p:
    b = p.chromium.launch()
    for route in ROUTES:
        ctx = b.new_context(viewport={"width": 390, "height": 844}, device_scale_factor=2,
                            user_agent="Mozilla/5.0 (Linux; Android 16; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        pg = ctx.new_page()
        errs, failed = [], []
        pg.on("console", lambda m: errs.append(f"{m.type}: {m.text}") if m.type in ("error", "warning") else None)
        pg.on("pageerror", lambda e: errs.append(f"pageerror: {e}"))
        pg.on("requestfailed", lambda r: failed.append(f"{r.method} {r.url} {r.failure}"))
        try:
            pg.goto(BASE + route, wait_until="networkidle", timeout=30000)
            pg.wait_for_timeout(1200)
            name = (route.strip("/").replace("/", "_") or "home")
            path = OUT / f"{name}.png"
            pg.screenshot(path=str(path))
            full = OUT / f"{name}-full.png"
            pg.screenshot(path=str(full), full_page=True)
            overflow = pg.evaluate("() => document.documentElement.scrollWidth > window.innerWidth + 2")
            report.append({"route": route, "shot": str(path), "consoleErrors": errs[:12], "failedRequests": failed[:8], "horizontalOverflow": overflow})
        except Exception as e:
            report.append({"route": route, "error": str(e)[:300]})
        ctx.close()
    b.close()

print(json.dumps(report, ensure_ascii=False, indent=1))
