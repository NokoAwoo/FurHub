#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

# 构建 FurHub Native（Compose 原生版，app2 模块）
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
source scripts/env.sh
MODE="${1:-release}"
if [ "$MODE" = "debug" ]; then
  TASK=":app2:assembleDebug"; SRC="app2/build/outputs/apk/debug/app2-debug.apk"; OUT="build/out/FurHubNative.apk"
else
  TASK=":app2:assembleRelease"; SRC="app2/build/outputs/apk/release/app2-release.apk"; OUT="build/out/FurHubNative.apk"
fi
START=$(date +%s)
./gradlew "$TASK" --console=plain --no-daemon
mkdir -p build/out
cp -f "$SRC" "$OUT"
echo "== 构建完成 $(( $(date +%s) - START ))s"
ls -lh "$OUT"
