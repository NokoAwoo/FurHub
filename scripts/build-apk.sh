#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

# 构建 FurHub APK（debug，签名可直接安装）
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
source scripts/env.sh
MODE="${1:-debug}"
if [ "$MODE" = "release" ]; then
  TASK=":app:assembleRelease"
  SRC="app/build/outputs/apk/release/app-release.apk"
  OUT="build/out/furhub-release.apk"
else
  TASK=":app:assembleDebug"
  SRC="app/build/outputs/apk/debug/app-debug.apk"
  OUT="build/out/furhub.apk"
fi
START=$(date +%s)
./gradlew "$TASK" --console=plain --no-daemon
mkdir -p build/out
cp -f "$SRC" "$OUT"
echo "== 构建完成 $(( $(date +%s) - START ))s"
ls -lh "$OUT"
echo "APK: $(realpath "$OUT")"
