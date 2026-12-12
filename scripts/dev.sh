#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

# 启动 JVM dev server（真实站点 + 真实 Web 资源），手机浏览器访问 http://127.0.0.1:<port>/
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
source scripts/env.sh
PORT="${1:-8787}"
exec ./gradlew :dev:run --console=plain --no-daemon -q --args="$PORT"
