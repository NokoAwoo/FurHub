# FurHub API 契约（前后端 + 站点适配器共用）

应用形态：**Android APK（Kotlin 壳 + WebView 前端）**，WebView 加载 `http://127.0.0.1:<随机端口>/`，
该端口由 App 内嵌的 Kotlin HTTP 服务器提供：静态资源 + `/api/*` + `/img` 图片代理。
开发期另有一个同契约的 JVM dev server（`:dev` 模块）和纯 mock 服务器，浏览器可直接访问。

所有接口同源（无 CORS）。返回 JSON（UTF-8）。错误统一为 `{"error":"code","message":"..."}` + 4xx/5xx。
时间戳统一 epoch millis。图片 URL 一律用相对路径 `/img?s=<siteId>&u=<percentEncoded原图URL>`（前端直接当 src 用）。

## 1. 数据模型

```ts
type SiteInfo = {
  id: string;              // e621 | furaffinity | furbooru | pixiv | inkbunny | sofurry
  name: string;            // 展示名，如 "e621"
  color: string;           // 主题色 hex，如 "#0b2b3a"
  caps: string[];          // SEARCH,HOT,NEW,TOP,ARTIST,NOVEL,TAGS,FOLLOWING,FAVORITES,LOGIN_PASSWORD,LOGIN_COOKIE,APIKEY
  loginModes: string[];    // password | cookie | apikey
  requiresAuthForNsfw: boolean;
  notes?: string;
};

type Author = { name: string; id?: string; url?: string; avatar?: string /* /img?.. */ };

type Item = {
  site: string;            // siteId
  id: string;              // 站内 id
  url: string;             // 站内页面链接
  title?: string;
  author?: Author;
  thumbnail?: string;      // 瀑布流用，已代理
  preview?: string;        // 中等图（详情背景用）
  width?: number; height?: number;
  rating?: "safe" | "questionable" | "explicit";
  tags?: string[];
  score?: number; favCount?: number; commentCount?: number; viewCount?: number;
  pageCount?: number;
  createdAt?: number;      // epoch millis
  kind?: "image" | "video" | "story" | "music" | "other";
  excerpt?: string;        // story 摘要
};

type Feed = { site: string; items: Item[]; page: number; hasMore: boolean; total?: number; error?: string };

type ImageRef = { thumbnail?: string; sample?: string; full: string; width?: number; height?: number };

type Comment = { id: string; author?: Author; text: string; createdAt?: number };

type PostDetail = {
  item: Item;
  descriptionHtml?: string;
  descriptionText?: string;
  images: ImageRef[];      // 多页作品；单图时 1 个
  sources?: string[];
  comments?: Comment[];
  novel?: NovelDetail;     // kind=story 时带全文
};

type ArtistProfile = {
  site: string; author: Author; bio?: string;
  stats?: Record<string, string>;
  isFollowing?: boolean;
  feed?: Feed;             // 该画师作品
  links?: { title: string; url: string }[];
};

type NovelDetail = {
  site: string; id: string; title: string; author?: Author;
  cover?: string; content: string;            // 纯文本，段落间 \n\n
  tags?: string[]; createdAt?: number; url?: string;
  chapters?: { id: string; title: string }[];
};

type TagSuggestion = { name: string; count?: number };
```

## 2. 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/ping` | `{ok:true, version, mode}` |
| GET | `/api/sites` | `{sites: SiteInfo[]}` |
| GET | `/api/config` | `{config: AppConfig}` |
| PUT | `/api/config` | body=AppConfig，返回 `{config}` |
| GET | `/api/feed?site=<id\|all>&mode=new\|hot\|top&period=day\|week\|month\|all&tag=&page=1&limit=30` | `{sections: Feed[]}`（site=all 时聚合所有启用站，并发） |
| GET | `/api/search?q=&sites=a,b&order=relevance\|new\|popular&page=1&limit=24` | `{query, sections: Feed[]}` |
| GET | `/api/post?site=&id=` | `{detail: PostDetail}` |
| GET | `/api/artist?site=&name=&page=1` | `{artist: ArtistProfile}` |
| GET | `/api/novels?site=&q=&page=1` | `{sections: Feed[]}`（kind=story） |
| GET | `/api/novel?site=&id=` | `{novel: NovelDetail}` |
| GET | `/api/tags?site=&q=` | `{tags: TagSuggestion[]}` |
| GET | `/api/following?site=<id\|all>&page=1` | `{sections: Feed[]}` |
| GET | `/api/auth/status` | `{sites:{[siteId]:{loggedIn:boolean, displayName?:string, mode?:string}}}` |
| POST | `/api/auth/login` | `{site, username, password}` → `{ok, message?, auth?}` |
| POST | `/api/auth/cookie` | `{site, cookie, extra?}` → `{ok, message?}` |
| POST | `/api/auth/logout` | `{site}` → `{ok}` |
| GET | `/api/tags/blacklist` | 由 config.blacklistTags 承担，无独立接口 |
| GET/POST/DELETE | `/api/favorites` | 本地收藏：POST body={item}，DELETE ?site=&id=，GET → `{items: Item[]}` |
| GET | `/api/history` | `{items: Item[]}` 最近浏览（本地，最多 300） |
| POST | `/api/history` | body={item} 记一条 |
| GET | `/api/translate/providers` | `{providers:[{id,name,style,model,baseUrl,configured}]}`（不含 key） |
| POST | `/api/translate` | `{texts:[string], target?, providerId?}` → `{translations:[string], provider, ms}` |
| POST | `/api/translate/test` | `{providerId}` → `{ok, message?, sample?}` |
| GET | `/img?s=<siteId>&u=<urlencoded>` | 图片字节；服务端补 Referer/UA、磁盘缓存、限流 |

AppConfig：

```ts
type AppConfig = {
  enabledSites: string[];        // 默认全部
  showNsfw: boolean;             // 默认 true
  blurNsfw: boolean;             // 默认 false（前端模糊命中而不是隐藏）
  blacklistTags: string[];
  theme: "dark" | "light" | "auto";
  accent: string;                // hex
  targetLang: string;            // 默认 "zh-CN"
  readerFontScale: number;       // 小说字号倍率，默认 1
  auth: Record<string, { username?: string; apiKey?: string; cookie?: string; extra?: Record<string,string>; displayName?: string }>;
  aiProviders: { id: string; name: string; style: "openai"|"anthropic"|"gemini"; baseUrl: string; model: string; apiKey: string }[];
  activeProviderId?: string;
  imageQuality: "thumb" | "preview" | "full"; // 瀑布流图片质量，默认 preview
};
```

## 3. 站点能力矩阵（v1 目标，按 recon 结果可能微调）

| site | SEARCH | HOT | NEW | TOP | ARTIST | NOVEL | TAGS | FOLLOWING | 登录方式 | 数据来源 |
|---|---|---|---|---|---|---|---|---|---|---|
| e621 | ✓ | ✓ | ✓ | ✓ | ✓ | - | ✓ | -（关注标签） | API Key（用户名+key） | 官方 JSON API（需 UA `FurHub/…`） |
| furaffinity | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | - | ✓ | Cookie（a,b） | FAExport 第三方 API |
| furbooru | ✓ | ✓ | ✓ | ✓ | ✓ | - | ✓ | - | - | Philomena JSON API |
| pixiv | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | - | ✓(cookie) | Cookie（PHPSESSID） | 网页 ajax API（匿名可用，R18 需 cookie） |
| inkbunny | ✓ | ✓ | ✓ | - | ✓ | ✓ | - | ✓ | 账号密码（官方 API，返回 sid） | 官方 JSON API |
| sofurry | ? | ? | ? | ? | ? | ✓ | ? | ? | 待 recon | 待定（SPA/HTML，必要时用 Jsoup） |

聚合语义：`site=all` = 并行请求所有 `enabledSites`（受 caps 限制），每站返回一个 section，单站失败只标记该 section `error`，不拖垮整体。

## 4. 前端硬性约定

- 纯静态资源，**无构建步骤**：`app/src/main/assets/web/` 下直接写 `index.html` + ES modules + CSS。禁止外网 CDN（离线可用）。
- 移动优先，视口 360–430dp；安全区 `env(safe-area-inset-*)`；深色为主，支持 light。
- 动画要华丽但不卡：CSS transform/opacity 为主，瀑布流图片懒加载 + 骨架屏 + 渐入；列表 60fps；避免超大 blur 层。
- 站点能力全部从 `/api/sites` 动态读取，不要硬编码某站一定有某功能；某站报错时展示优雅的错误态。
- 所有 API 走 `fetch`，统一封装（超时、重试、错误 toast）。
- NSFW 模糊：`rating==="explicit"||"questionable"` 且 `blurNsfw` 时前端加 blur + 点击查看；`showNsfw=false` 时后端已过滤，前端无需处理。
- 小说 AI 翻译：底部工具条选择/配置 provider →「翻译本章」按 1200~1800 字分批调 `/api/translate`，逐段替换显示，可切原文/译文/对照，进度条 + 可取消；结果缓存在前端内存 + localStorage。

## 5. 开发/测试途径

- 前端：写 `tools/mock-server.mjs`（node 内置模块，无依赖）提供假数据，手机浏览器打开 `http://127.0.0.1:8788` 截图验收。
- 后端/联调：`bash scripts/dev.sh` 启动真实 dev server（`:dev` 模块，端口 8787），手机浏览器直接访问。
- APK：`bash scripts/build-apk.sh` 构建，产物 `build/out/furhub.apk`。

## 6. Android 原生桥（仅 APK 内 WebView 可用，浏览器里 `window.FurHubNative` 为 undefined）

APK 的 WebView 注入了 `window.FurHubNative`（JavascriptInterface）。前端必须做能力检测。

| 方法 | 说明 |
|---|---|
| `FurHubNative.webLogin(site, url, label)` | 打开原生「网页验证/登录」页（真实 WebView，可过 Cloudflare / 登录站点）。用户点「完成」后，App 自动保存该站 Cookie + WebView UA/client hints 到后端配置，并回调 `window.__furHubWebLogin(jsonString)`。site: `furaffinity` / `pixiv`；url 例如 `https://www.furaffinity.net/`、`https://www.pixiv.net/`；label 显示在页头。 |
| `FurHubNative.toast(text)` | 原生 Toast（可选） |
| `FurHubNative.openExternal(url)` | 用系统浏览器打开外部链接 |
| `FurHubNative.vibrate(ms)` | 震动（可选） |
| `FurHubNative.version()` | 返回版本号字符串 |

回调约定：前端在 boot 时定义
```js
window.__furHubWebLogin = (jsonString) => {
  const { site, ok } = JSON.parse(jsonString || "{}");
  // 刷新 /api/auth/status、提示成功/失败、重新加载当前列表
};
```

**FurAffinity 特别说明**：FA 官网被 Cloudflare 拦截，必须先在 APK 里用上面的 `webLogin("furaffinity", ...)` 让用户点一次「Verify you are human」（并登录 FA 效果更好），之后后端才能直接抓 FA 页面。
当 `/api/feed` 等返回的 section.error 含「验证」（或后端错误码 `fa_need_verify` / `fa_challenge`）时，前端应显示一个「去网页验证」按钮，直接调用 `FurHubNative.webLogin("furaffinity", ...)`。
**Pixiv** 同理：`webLogin("pixiv", "https://www.pixiv.net/")` 后导入 PHPSESSID，解锁 R18/关注流。
开发模式（dev server / mock）里没有原生桥，按钮文案降级为提示「需在 APK 内使用」。
