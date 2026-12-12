# FurHub Native (app2) 开发契约 —— v2.0 Jetpack Compose

用户反馈 WebView 架构卡顿，v2 改为**原生 Compose**：`app2` 模块（applicationId `com.furhub.app`，名字 "FurHub Native"，可与旧 WebView 版共存安装）。复用 `:core` 全部站点适配器/翻译，**不再有本地 HTTP 服务/网页**。

## 模块结构（每人只写自己的文件）
```
app2/src/main/java/com/furhub/app/
  MainActivity.kt, ui/Nav.kt, ui/UiBus.kt        [Lead]
  ui/theme/**, ui/components/**                  [Lead]
  data/**（AppRepo/Images/LinkMapper）            [Lead]
  web/WebLoginActivity.kt                        [Lead]
  ui/screens/DiscoverScreen.kt                   [native-a]
  ui/screens/SearchScreen.kt                     [native-a]
  ui/screens/ArtistScreen.kt                     [native-a]
  ui/screens/DetailScreen.kt, ViewerScreen.kt, VideoPlayer.kt  [native-b]
  ui/screens/NovelsScreen.kt, ReaderScreen.kt, MeScreen.kt, SettingsScreen.kt, LoginPanels.kt  [native-c]
```
共享文件（Nav/UiBus/theme/components/data）只读；需要新增共享组件给 Lead 发消息。每个 screen 文件可自由新增同名前缀的辅助文件（如 `SearchComponents.kt` 仅自己用）。

## 数据 API：`AppRepo`（object，直接调用，全 suspend）
```kotlin
val cfg by AppRepo.config.collectAsState()      // AppConfig（enabledSites/showNsfw/blurNsfw/furryOnly/auth/aiProviders/...）
AppRepo.updateConfig { it.copy(...) }
AppRepo.sites: List<Site>; AppRepo.siteInfo(id): SiteInfo?; AppRepo.site(id): Site?
suspend AppRepo.feed(siteIds: List<String>?, mode: FeedMode, period: Period, tag: String?, page: Int, limit: Int): List<Feed>
suspend AppRepo.search(query: String, siteIds: List<String>?, order: SearchOrder, page: Int, limit: Int): List<Feed>
suspend AppRepo.following(siteIds: List<String>?, page: Int): List<Feed>
suspend AppRepo.post(site: String, id: String): PostDetail
suspend AppRepo.artist(site: String, name: String, page: Int): ArtistProfile
suspend AppRepo.novels(siteIds: List<String>?, query: String?, page: Int): List<Feed>
suspend AppRepo.novel(site: String, id: String): NovelDetail
suspend AppRepo.tagSuggest(site: String?, q: String): List<TagSuggestion>
suspend AppRepo.actionState(site, id): ActionState?
suspend AppRepo.interact(site, id, action): ActionState?      // fav_add/fav_remove/vote_up/vote_down/unvote/like/unlike
suspend AppRepo.login(site, username, password): SiteAuth       // Inkbunny/e621(api key)/Rule34
suspend AppRepo.validateCookie(site, cookie, extra): Boolean     // 粘贴 Cookie
fun AppRepo.saveApiKey(site, username, apiKey)
fun AppRepo.logout(site); fun AppRepo.authStatus(): Map<String,SiteAuthStatus>
suspend AppRepo.translate(texts, target?): TranslateResponse
fun AppRepo.providers(): List<ProviderInfo>; suspend AppRepo.testProvider(id): SimpleResult
fun AppRepo.favorites()/history(); fun toggleFavorite(item): Boolean; fun addHistory(item)
```
`Feed { site, items: List<Item>, page, hasMore, total, error }`；`Item` 字段：site/id/url/title/author/thumbnail/preview/width/height/rating/tags/score/favCount/commentCount/viewCount/pageCount/createdAt/kind("image"|"video"|"story")/excerpt。图片 URL 一律是 `/img?s=..&u=..` 相对串。

## 图片：`SiteImage(proxyUrl, modifier, contentScale)`（ui/components/Common.kt）
已带站点 Referer/UA 直连 + 磁盘缓存；**不要自己拼 URL**。头像用 `AvatarFallback(name, color, size, avatarUrl)`。

## 共享组件（ui/components）
`FunTopBar(title, subtitle, onBack, actions)`、`SitePill(info, selected, onDot, onClick)`、`PillSelector(options, selected, modifier, onSelect)`、`FeedCard(item, siteInfo, onClick)`、`ShimmerBox`、`LoadingFeed`、`SectionError(message,onRetry,extraLabel,onExtra)`、`EmptyState(title,desc,actionLabel,onAction)`、`TagFlow(tags,onTag)`、`BottomBar`、`ScoreStat(value,label)`、`statText(v)`、`ratingColor/ratingLabel`、`DescriptionHtml(html,fallbackText,collapsedLines,onOpenLink)`、`SeriesBar(first,prev,next,last,index,total,onOpen)`、`Fur` 调色板。
`data/LinkMapper.mapUrl(url): Route?`（站内链接→App 路由）、`LinkMapper.extractSeries(descriptionHtml): SeriesNav?`。

## 路由/导航（ui/Nav.kt）
`nav.push(Route.Detail(site,id))`、`Route.Artist(site,name)`、`Route.Reader(site,id)`、`nav.pop()`、`nav.replaceTab(route)`、`nav.openSearch(query)`。返回键已由 MainActivity BackHandler 处理。

## 交互/反馈
`UiBus.show("提示")` → Snackbar；`UiBus.openWebLogin(site, url, label)` 打开原生网页验证（FA=`https://www.furaffinity.net/`，Pixiv=`https://www.pixiv.net/`，SoFurry=`https://www.sofurry.com/`）。
`Toast/对话框/底部弹层`用 Material3 自带。

## 设计规范（务必一致）
- 深色霓虹兽圈风：`Fur.bg` 背景、`Fur.surface` 卡片、18dp 圆角、1dp 细边 `Fur.line`、文字 `Fur.text/Fur.dim/Fur.faint`、强调 `Fur.accent(紫)/accent2(青)`。
- 动效要“华丽但 60fps”：`animateFloatAsState/Tween/Spring`、`AnimatedVisibility`、`AnimatedContent`、`animateItemPlacement`、共享元素可用 `SharedTransitionLayout`（Compose 1.7，可选）。避免每一帧昂贵测量；列表用 Lazy 系列 + key。
- 移动端 390dp 宽，edge-to-edge；顶部 `statusBarsPadding()`，列表/底部 `navigationBarsPadding()`（MainActivity 会加 bottomBar padding，detail/reader 等全屏页自己处理）。
- 骨架屏 + 错误态 + 空态必须做；加载中不可白屏。
- 中文文案；点击目标 ≥44dp。

## 验收
- `cd <项目根目录> && source scripts/env.sh && ./gradlew :app2:assembleDebug --console=plain --no-daemon` 必须 BUILD SUCCESSFUL（共享 gradle 锁，失败提示等待就等 60s 重试；编译约 30-60s）。
- 无法在本机跑 Android 模拟器/截图（这是手机环境），所以务必代码健壮：try/catch、空数据、长列表、无网络、未登录都要有合理 UI。
- 完成后 send_message 给 Lead：完成项、文件、已知风险、需要真机验证点。
