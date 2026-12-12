# SPDX-FileCopyrightText: 2026 FurHub Authors
# SPDX-License-Identifier: GPL-3.0-only

# 保持 Kotlin 序列化与 OkHttp 基础行为；目前未开启 minify。
-keepattributes *Annotation*
-dontwarn okhttp3.**
-dontwarn okio.**
