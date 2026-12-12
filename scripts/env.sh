#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

# FurHub 构建环境变量
#
# 这里不再写死具体机器的路径（写死会让别人 clone 后构建失败）。
# 优先级：已存在的环境变量 > 可选覆盖文件 scripts/env.local.sh。
#
# 想固定自己机器的路径，就新建 scripts/env.local.sh（已被 .gitignore 忽略），例如：
#   export ANDROID_HOME="$HOME/Android/Sdk"
#   export JAVA_HOME=/path/to/jdk-17
#
# 注意：本文件会被 set -e 的脚本 source，因此所有语句都必须返回 0，
# 不能用 `[ ... ] && cmd` 这种「条件为假就返回 1」的写法。

_here() { cd "$(dirname "${BASH_SOURCE[0]}")" && pwd; }
FH_SCRIPTS_DIR="$(_here)"

# 可选的本机私有配置（不提交到仓库）
if [ -f "$FH_SCRIPTS_DIR/env.local.sh" ]; then
  # shellcheck disable=SC1091
  . "$FH_SCRIPTS_DIR/env.local.sh"
fi

# Android SDK：优先沿用外部变量，否则尝试常见安装位置
if [ -z "${ANDROID_HOME:-}" ]; then
  for _candidate in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" /opt/android-sdk /usr/lib/android-sdk; do
    if [ -d "$_candidate" ]; then
      ANDROID_HOME="$_candidate"
      break
    fi
  done
fi
export ANDROID_HOME="${ANDROID_HOME:-}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"

# JDK 17：Android Gradle Plugin 8.x 的最低要求
if [ -z "${JAVA_HOME:-}" ] && command -v java >/dev/null 2>&1; then
  _java_home="$(java -XshowSettings:properties -version 2>&1 | awk -F'= ' '/java.home/ {print $2; exit}')"
  if [ -n "$_java_home" ]; then
    export JAVA_HOME="$_java_home"
  fi
fi

# 往 PATH 前插目录（幂等、永远返回 0）
_add_path() {
  if [ -n "${1:-}" ] && [ -d "$1" ]; then
    case ":$PATH:" in
      *":$1:"*) ;;
      *) PATH="$1:$PATH" ;;
    esac
  fi
  return 0
}

_add_path "${JAVA_HOME:+$JAVA_HOME/bin}"
_add_path "${GRADLE_HOME:+$GRADLE_HOME/bin}"
_add_path "${ANDROID_HOME:+$ANDROID_HOME/cmdline-tools/latest/bin}"
_add_path "${ANDROID_HOME:+$ANDROID_HOME/platform-tools}"
export PATH

if [ -z "${ANDROID_HOME:-}" ] || [ ! -d "${ANDROID_HOME:-/nonexistent}" ]; then
  echo "⚠️  未找到 Android SDK。请设置 ANDROID_HOME，或写入 scripts/env.local.sh" >&2
  echo "    Android SDK 下载：https://developer.android.com/studio#command-tools" >&2
fi
