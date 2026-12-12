# FurHub · 兽集

[![License: GPL-3.0](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-green.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-purple.svg)

> **Furry 插画 & 小说聚合浏览器（Android）** — 在一个 App 里浏览 FurAffinity、e621、Furbooru、Pixiv、Inkbunny、SoFurry、Weasyl、Rule 34 的插画与小说，支持 AI 翻译。

>
> **English:** FurHub is an Android client that aggregates furry illustration and literature feeds from FurAffinity, e621, Furbooru, Pixiv, Inkbunny, SoFurry, Weasyl and Rule 34, with built-in AI translation. Kotlin / Jetpack Compose. **This project contains source code only — no media, no user data, no credentials.**

> ⚠️ **18+ / NSFW 提示**：本 App 默认开启成人内容开关（用户可自行关闭）。本仓库**只包含源代码**，不包含任何成人图像、作品内容或第三方素材。请自行确认所在地区的法律法规。

## 特性

- 🖼 **聚合瀑布流**：热门 / 最新 / 最高赞 / 时间范围，多站点并发聚合，单站失败不影响整体。
- 🔍 **聚合搜索**：一次搜索所有站点，按站点分区展示；标签联想、排序、评级过滤。
- 🎨 **华丽动效前端**：深色霓虹兽圈风、玻璃拟态、瀑布流渐入、骨架屏、页面转场、手势操作。
- 🔐 **账号登录**：Inkbunny 账号密码（官方 API）、e621 API Key、FurAffinity / Pixiv / SoFurry / Weasyl 站内 WebView 网页登录（自动保存 Cookie）。
- 📚 **小说 + AI 翻译**：FA / Inkbunny / Pixiv / SoFurry 小说阅读器；支持 DeepSeek、OpenAI、Gemini、Claude、硅基流动、OpenRouter、智谱、Kimi 等厂商，填 API Key 即可按段落翻译，原文/译文/对照三种模式。
- 🐾 **兽圈优先过滤**：通用站点（Pixiv / Rule 34）默认只显示兽人内容，可在设置关闭。
- ▶️ **全屏查看 / 视频播放**：双击/双指缩放、翻页、下滑退出、原图加载；e621 / Inkbunny / SoFurry 视频内嵌播放（支持 Range）。
- 🔗 **站内链接智能跳转**：来源链接、FA 系列 FIRST / PREV / NEXT / END 一键跳转；简介支持 AI 翻译。
- ♥ **站内互动**：e621 收藏 + 赞/踩、FurAffinity 收藏 + 关注画师、SoFurry 点赞——同时保留本地收藏。
- ⚙️ **本地优先**：收藏、历史、配置、图片缓存全在本机；内置图片代理解决防盗链 / CORS；无外网 CDN 依赖。

当前版本：**v3.2.3（原生 Compose 版，模块 `app2`，包名 `com.furhub.app`）**
另含 v1.2.1 WebView 版（模块 `app`，包名 `com.furhub`，保留备用，可与新版共存安装）。

## 目录结构

```
FurHub/
├── app2/                     # ⭐ 主版本：Jetpack Compose 原生 App（com.furhub.app）
├── app/                      # 旧版：Android 壳（WebView + 内嵌 HTTP 服务器，com.furhub）
│   └── src/main/assets/web/  # 纯静态前端（HTML/CSS/ES modules）
├── core/                     # 纯 Kotlin JVM：站点适配器 / API 路由 / AI 翻译 / 图片缓存
│   ├── src/main/kotlin/com/furhub/
│   │   ├── sites/            # 站点适配器（e621 / FA / Furbooru / Pixiv / Inkbunny / SoFurry / Weasyl / Tbib / Rule34）
│   │   ├── server/           # MiniServer + AppCore 路由 + ImageProxy
│   │   ├── translate/        # 多厂商 AI 翻译
│   │   └── core/             # 数据模型 / HTTP / 配置
│   └── src/test/             # 解析器单测 + 真实页面快照 fixture
├── dev/                      # JVM 开发服务器（浏览器直接调试）
├── docs/                     # 架构、API 契约、各站点调研笔记
├── tools/                    # mock 服务器
├── scripts/                  # 构建 / 调试脚本
├── CHANGELOG.md              # 版本变更日志
├── LICENSE                   # GNU GPL v3.0 全文
└── README.md
```

每个源文件顶部都带有 SPDX 声明，机器可读：

```
// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only
```

变更历史见 [CHANGELOG.md](CHANGELOG.md)。

**架构（v3.x 原生版）**：Compose UI → `:core` 的站点适配器（OkHttp 直连各站点接口）→ 本地缓存。
旧版 WebView 架构为：WebView 加载 App 内嵌服务器（`127.0.0.1:18760`）→ 前端只访问同源 `/api/*` 与 `/img`。

## 环境要求

### 运行环境（装在手机上）

| 项 | 值 |
|---|---|
| 最低系统版本 | **Android 8.0（API 26）** |
| 目标系统版本 | Android 14（API 34） |
| 说明 | API 26 = Android 8.0 Oreo（2017 年发布）。低于此版本的设备无法安装。 |

### 构建环境（在电脑上编译）

| 组件 | 版本 |
|---|---|
| JDK | 17（AGP 8.x 要求） |
| Android SDK | Platform 35 + Build-Tools |
| Gradle | 8.9（用仓库自带 wrapper 即可，无需另装） |
| Kotlin | 2.0.21 |

`ANDROID_HOME` 需指向你的 SDK。可在 `scripts/env.local.sh`（已被 `.gitignore` 忽略）里固定本机路径，例如：

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
```

> 若你在 aarch64 / proot 等非常规环境构建，需要自己补 aapt2 包装，请把
> `android.aapt2FromMavenOverride=<你的路径>` 写进**用户级** `~/.gradle/gradle.properties`，
> 不要写进仓库里的 `gradle.properties`。

## 构建

```bash
source scripts/env.sh
./gradlew :app2:assembleDebug        # 原生版 APK
scripts/build-native.sh              # 产物 build/out/FurHubNative.apk

./gradlew :app:assembleDebug         # 旧 WebView 版
scripts/build-apk.sh                 # 产物 build/out/furhub.apk
```

产物默认使用 debug 签名，可直接安装。**正式发布请自行生成 release keystore，切勿把 keystore 提交到仓库。**

## 开发调试

```bash
scripts/dev.sh                # JVM dev server: http://127.0.0.1:8787/（浏览器调试同一套 core）
node tools/mock-server.mjs    # 纯 mock 数据: http://127.0.0.1:8788/
```

改 `app/src/main/assets/web/` 下文件后刷新浏览器即可，无需重装 APK；Kotlin 改动需重新构建。

## 首次使用

1. 安装 APK（允许安装未知来源）。
2. 打开 App → 设置 → AI 翻译：选厂商填 API Key（DeepSeek 便宜且中文好）→ 点「测试连接」。
3. 设置 → 站点登录：
   - **Inkbunny**：直接填账号密码（官方 API）。
   - **e621**：网站 Settings → API Key 生成后，填用户名 + Key。
   - **FurAffinity / Pixiv / SoFurry / Weasyl**：站内网页登录或粘贴浏览器 Cookie（见设置页内说明）。
4. 发现页开始逛；小说页可翻译。

> 🔒 **API Key / Cookie / 账号密码只保存在你的手机本地**，不会上传到任何服务器（除了你自己配置的 AI 厂商用于翻译）。

## 站点数据来源

| 站点 | 数据来源 | 备注 |
|---|---|---|
| e621 | 官方 JSON API | 匿名只读；登录需 API Key |
| FurAffinity | 站内 WebView 网页验证 + 直连 FA HTML（Jsoup 解析） | 需用户在 App 内过一次人机验证 |
| Furbooru / Tbib | Philomena 风格 JSON API | 匿名只读 |
| Pixiv | 网页 ajax API | 匿名 SFW；Cookie 解锁 R18 / 关注 |
| Inkbunny | 官方 JSON API | 支持账号密码登录 |
| SoFurry | 站点内部 JSON API（非公开） | 可能随站点改版失效，已做防御式解析 |
| Weasyl | 站点 HTML / JSON | 匿名只读 |
| Rule 34 | dapi（Gelbooru 风格） | 需 user_id + API Key；默认只显示兽人内容 |

## 参与贡献

欢迎提 Issue 和 Pull Request。提交前请：

1. **不要**提交任何 API Key、Cookie、密码、keystore 或 `local.properties`。
2. **不要**提交从各站点下载的作品文件（图片 / 小说 / PDF）作为测试数据。
3. 站点改版导致解析失败的修复，请附上「脱敏后」的页面结构说明，而不是原始页面。

## 免责声明

- 本项目**仅为个人浏览聚合工具**，与 FurAffinity、e621、Furbooru、Pixiv、Inkbunny、SoFurry、Weasyl、Rule 34 等站点**无任何隶属或合作关系**。
- 所有作品、文字、图像的版权归**原作者**及相应站点所有。本 App 不存储、不分发作品内容。
- 请遵守各站点的服务条款与 robots 规则，**勿用于批量爬取、镜像或二次分发**。
- 部分站点接口非官方公开接口，随时可能失效；因此导致的解析错误不构成对本项目的担保。
- 成人内容默认开启，可在设置中关闭。**未成年人请勿使用。**

## 许可证

本项目源代码采用 **GNU General Public License v3.0（GPL-3.0）** 发布，全文见 [LICENSE](LICENSE)。

每个源文件顶部均包含 [SPDX](https://spdx.dev/) 标识，便于机器识别许可证：

| 文件类型 | 声明形式 |
|---|---|
| `.kt` / `.kts` / `.js` / `.mjs` | `// SPDX-License-Identifier: GPL-3.0-only` |
| `.css` | `/* SPDX-License-Identifier: GPL-3.0-only */` |
| `.sh` / `.py` / `.pro` | `# SPDX-License-Identifier: GPL-3.0-only` |
| `.html` | `<!-- SPDX-License-Identifier: GPL-3.0-only -->` |

> 注意用的是 `GPL-3.0-only`（而非 `GPL-3.0-or-later`），即**仅限** GPL 第 3 版。

```
Copyright (C) 2026 FurHub Authors

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, version 3 of the License.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```

用大白话说，GPL-3.0 意味着：

- ✅ 你可以自由使用、修改、分发本项目，甚至商用；
- ⚠️ 但如果你分发修改后的版本，**必须同样以 GPL-3.0 开源你的修改**，并提供完整源码；
- ⚠️ 必须保留版权声明和许可证，且不能附加额外限制。

**GPL 只覆盖本仓库的源代码**，不覆盖任何第三方站点的内容、商标或数据。
仓库中的页面快照 fixture 仅用于解析器单元测试，版权归原站点所有。

> 如果你打算让本项目闭源分发（例如上架付费应用），需要先联系作者获得例外授权，或改用允许闭源的许可证。

### 依赖许可证兼容性

本项目选用 GPL-3.0 而非 GPL-2.0，一个重要原因是下面这些依赖为 Apache-2.0 许可——**Apache-2.0 只与 GPL-3 兼容，与 GPL-2 不兼容**：

| 依赖 | 许可证 | 与 GPL-3.0 兼容 |
|---|---|---|
| OkHttp / kotlinx-* / Coil / AndroidX / Compose | Apache-2.0 | ✅ |
| Jsoup | MIT | ✅ |
| JUnit 4（仅 `testImplementation`，不随产物分发） | EPL-1.0 | ✅（仅测试期使用） |

> 如果你以后新增依赖，请先确认其许可证不是 GPL 不兼容的（如 CDDL、EPL、专有许可），
> 否则会与 GPL-3.0 冲突。

