# 书巢（reader）— 极简墨水屏阅读器

需求与边界只看 `SPEC.md`，不得擅自扩展范围。按 M1 → M4 一个里程碑一个 session 推进。

## 环境（本机没有 Android Studio）

- JDK：`/opt/homebrew/opt/openjdk@17`（已写进 `gradle.properties` 的 `org.gradle.java.home`；shell 里跑 `./gradlew` 前仍需 `export JAVA_HOME=/opt/homebrew/opt/openjdk@17`）
- Android SDK：`/opt/homebrew/share/android-commandlinetools`（`local.properties`）
- 真机：墨案 Pantone6，adb 直连。实测是 **Android 14 / API 34**、1072×1448、density 300（≈572×772dp），不是 SPEC 写的 Android 11
- **局域网 adb**（2026-12-06）：设备 adb shell 是 root，已 `setprop persist.adb.tcp.port 5555`，重启后仍监听。
  `adb connect 192.168.50.104:5555`（IP 变了就看设备 Wi-Fi 详情）；USB 同时插着时命令要加 `-s`
- 设备会休眠，截图前先 `adb shell input keyevent KEYCODE_WAKEUP`
- **`adb shell input tap/swipe` 的坐标和 `screencap` 截图像素 1:1**（2026-10-25 核对过所有点中 / 没点中的记录）。
  早先以为面板横装（installOrientation 270）会让坐标被缩放，是误判：没点中的那几次都点在了封面之间的空隙里。
  点格子要点封面中心；脚本里翻页用 `KEYCODE_VOLUME_DOWN/UP`（app 本来就认）
- 硬件：RK3568（4×Cortex-A55 @1.8GHz，没有大核）、4GB、eMMC + f2fs、Kaleido 彩色屏（4096 色）、vsync 40Hz；
  系统**没有**向第三方 app 暴露任何墨水屏刷新 API（无 service、无 framework jar），刷新只能按系统的来
- 正式签名：`~/.android/shuchao-release.jks`，凭据在根目录 `keystore.properties`（gitignore，备份在 `~/.android/shuchao-keystore.properties`）。
  没有这个文件 release 退回 debug 签名，和发布版互相装不上。仓库公开在 github.com/zhenlonghe/shuchao，发版 = `git tag -a vX.Y.Z` + `gh release create` 附 APK

## 命令

```sh
./gradlew :app:testDebugUnitTest          # JVM 单测（ZipReader / OPF 解析 / 排序）
./gradlew :app:assembleRelease            # release 用 debug 签名，可直接 adb install -r
./gradlew :app:assembleBenchmark          # 只为采 baseline profile：同 release，但 R8 不混淆、不优化（见下「baseline profile」）
adb install -r app/build/outputs/apk/release/app-release.apk   # 首次装正式签名版要先卸载 debug 签名版
```

性能指标一律用 **release** 构建测（debug 下 Compose 冷启动 3s+，没有参考价值）。
冷启动到书架：`adb logcat | grep "Fully drawn"`；扫描耗时：`adb logcat -s LibraryScanner`。

## 进度

- [x] **M1 书架**（2026-09-17）：304 本测试库，冷启动到书架 ≈ 0.8s，全量扫描 ≈ 9s，增量重扫 ≈ 1s，PSS ≈ 39MB
  - 2026-12-10 增量重扫 1.1s → 0.65s（真机书库 9 个文件夹）：几乎全花在 SAF 列目录上（系统那边 ≈ 2ms/条目），顶层之后各套文件夹改为并行查（8 路；
    系统吞吐有限，再多没用）；书 id 的十六进制不用 `String.format`（`shortId`，有单测锁住和旧写法逐字相同）。
    再快只能按文件夹 mtime 跳过没变的文件夹，但同名原地替换的书会漏掉，没做
  - 同日按用户要求打磨：4×3、去标题去横线、设置页只剩「书库文件夹」（11-03 去掉了「关于」，版本号改成页面最底下一行灰色小字）
- [x] **M2 文字阅读器**（2026-09-17）：最初用 Readium 3.3.0（现在只作为「原版」模式保留，默认走原生文字引擎，见下）。以下是 Readium 的数据：章内翻页 ≈ 125ms，跨章 ≈ 175ms；开书到首页 ≈ 1.4s（章首）/ 1.8s（章中恢复），
  首次开书（WebView 冷）≈ 2.4s —— **略超 §9 的 1.5s**，时间几乎全在 Readium/WebView 内部（我们自己的开书只占 ≈ 250ms）。阅读中 PSS ≈ 160MB
- [x] **M3**：「文字 / 漫画」两种模式各存一套偏好；**不做**对比度增强、RTL 方向切换（用户决定）。
  漫画最初沿用 Readium，用户反馈「进书要等 4s」后改成**直读**（不经 WebView，见下）：真机录屏实测，点开到出图 2.5s → **0.25s**，
  每翻一页 CPU 约 920ms → 85ms
- [x] **M4 墨水屏打磨**（2026-09-17）：录屏逐帧审计（见下）。冷启动到书架 ≈ 0.8–0.9s 且只刷一次屏；阅读页静止时 CPU ≈ 0；
  §7 黑帧整页刷新按用户「刷新按系统的来」**未做**；开书 cold ≈ 2.1s / warm ≈ 1.5s 仍略超 §9（瓶颈在 Readium/WebView 内部，两种预热都试过、不值）

## 用户后续决定（覆盖 SPEC）

- **没有设置页**（用户 2026-12-30，下面提到「设置页 / 设置」的都以这条为准）：只给自己这台设备用，书固定在 `/sdcard/Books`、字体在 `/sdcard/Fonts`（`ui/Saf.kt` 的 `LIBRARY_FOLDER` / `FONTS_FOLDER`）。
  搜索框右端从齿轮换成 `ic_stats`，直接进阅读统计；胶囊里的图标（放大镜 / 返回 / 清空 / 统计）同一个 `SecondaryInk` 灰、上屏同为 ≈ 2px 粗；书库选择、「重新扫描」（下拉两次就是）、版本号都去掉了。
  SAF 授权必须由人点一次（重装后），所以选择器直接停在这两个目录：书架空着时点「选择书库文件夹」，字体面板没授权时点「选择字体文件夹…」。
  授权失效 / 写不进 `Marginalia.txt` 时，搜索框里写一句，点那句话重选（真机用假 URI 走过一遍）
- 设置页**不提供**：音量键翻页、默认漫画方向、漫画对比度增强、整页刷新间隔——「这些按系统的来」。对应 DataStore 键已删除。
  M2–M4 涉及这几项时不要再做 app 内开关；具体行为（尤其 §7 黑帧刷新、§5.5 对比度增强是否还做）动手前先和用户确认

## 名字与图标
- 应用名 **墨案**（`strings.xml`，用户 2026-10-29 定，之前叫「书巢」）；包名仍是 `dev.zhenlong.reader`
- 图标（2026-10-29，用户要「有质感」，试过一版衬线「墨」字 + 朱印，用户要求回到原来的翻开书页上优化）：
  原稿 `design/shuchao-icon-original.svg` 的几何不变，加层次——底 **#00B8FF 亮蓝**（用户 2026-12-24 要求接近桌面的微信读书 / 浏览器，原为中墨 #628794；
  桌面会把图标颜色压深一档，上屏实测 #00A0FF，浏览器是 #00A1FF，所以源色要取浅）、
  后层「巢」#A8DFFA、书页纸色 #F4F1E8（不用纯白）、脊旁一道折痕暗面 #E8E3D6。全部平涂。
  **黑线勾勒**（用户 2026-12-24，和桌面其它图标一致）：外框、书页、后层、书脊都是桌面上约 2px 的黑线；原来垫着的两张薄纸和巢的暗面因此去掉（会和黑线糊在一起）。
  圆角外框和蓝底画在**前景**里，自适应图标底层是白的（`ic_launcher_background`），四角露白，同微信读书
  **生成**：`python3 design/mkicon.py design/moan-icon.svg app/src/main/res/drawable/ic_launcher_foreground.xml`（左半边路径镜像出右半边；
  1.2× 放大映到 108dp，同上一版）。改颜色 / 几何只改脚本，不手改 XML

## 已定的实现取舍

### 视觉约定（2026-11-26 布局审计后收拢，都在 `ui/InkTheme.kt`）
- 除阅读统计页（用户 2026-12-30 要用彩色，见「阅读时长」）外，颜色只有黑、白、`SecondaryInk` #5A5A5A（说明 / 标签字）、`EdgeGray` #999（描边、细轨、工具条分隔线、滑块未选段），不要在页面里再写色值
- **哪里用颜色**（用户 2026-12-30）：黑白 300ppi、彩色 150ppi（一个彩色像素 ≈ 1dp）。字、图标、细线、选中状态一律黑 / 灰；颜色只给色块、只在它说明点什么的地方（划线、统计、书签带）和实物上（搁板、书壳），宽度至少 3–4dp。
  例外：统计书单的黑字压在浅蓝横条上，用户看过真机说观感不错，留着
- **系统会压暗颜色**（2026-12-30 截图量的）：上屏每个通道都套一条约 γ1.42 的曲线（#1F85DE → #0D65D1、#B5DAF7 → #9CCCF4），所以截图比源色深、浓；选色按截图里的结果看
- 字号走 `InkType` 阶梯：统计大数 34 / 中数 22 · 标题 18 · 正文 16 · 控件 15 · 说明 13 · 小字 12 · 页眉页脚 11（目录项 17sp 是用户定的例外）
- 所有顶栏 56dp（`TopBarHeight`），「← 标题」用 `TitleBar`；定高行里的文字高度按 sp 算（系统字号放大不裁字）
- **浮动小窗是一家**（用户 2026-12-29，`ui/Bubble.kt`）：颜色条、查词 / 脚注小窗、书架长按菜单都是白底、1px 黑框、8dp 圆角，无阴影；里面不画分隔线，靠留白分组。
  指着某样东西的加尖角（`BubbleShape` + `bubbleX`）；颜色条不带尖角
- 只有图没有字的可点元素要补 `semantics`（书架格子 = 书名 + 册数 + 进度；滑块 / 滚动提示条带档位和翻屏动作）

### 墨水屏审计（M4）
- **审计方法**：`adb shell screenrecord` 录一段操作 → `ffmpeg -vf mpdecimate` 去重后平铺成一张图，数「一次操作产生了几帧不同画面」。
  瞬切 = 恰好 1 帧。审计时把三个 `*_animation_scale` 设成 1（设备出厂是 0），**做完务必改回 0**
- 结果：书架翻屏 / 进出一套 / 设置 / 阅读翻页 / 工具条 / 面板 / 目录，全部单帧。剩下的多帧只有系统自己的状态栏隐现（scale=0 时也是瞬切）
  → 10-28 试过全 app 隐藏状态栏、书架顶上自绘时间 / 电量；**11-01 用户要求改回系统状态栏**：书架 / 设置用 `stableSystemBarsPadding()`
  （按「栏始终在」让开，从阅读器回来时整页不跳），阅读器 `Immersive()` 隐藏、离开时还原。自绘的那行已删，`ui/Clock.kt` 只剩阅读页脚用的 `currentTime()`
- 启动只刷一次屏，靠三件事：`windowIsTranslucent`（Android 12+ 无视 `windowDisablePreview`，只有半透明窗口不套启动画面）、
  `windowBackground` 透明 + 书库没备好时 `ShelfScreen` 什么都不画（桌面一直留到完整书架出现）、
  `ReaderApp.preloadFirstScreen` 先把首屏 12 张封面送进 Coil 内存缓存再放出书库数据
- 窗口是透明的，所以**每个页面必须自己铺满白底**，且窗口不能被键盘挤小（会漏出桌面）→ 全 app edge-to-edge
  （`setDecorFitsSystemWindows(false)`）+ `imePadding()`；状态栏 37dp，书架 / 设置自己让开（设备没有导航栏）
- 阅读器揭开白色遮罩比 `onPageChanged` 晚 120ms：WebView 的画面比回调晚一两帧上屏，否则页脚先于正文出现
- 从阅读器回到搜索状态的书架不再自动弹键盘（只有刚点开搜索时才要焦点）
- Manifest 里移除了 media3 带进来的 `WAKE_LOCK` / `ACCESS_NETWORK_STATE` 权限和 EmojiCompat 启动初始化；无 Service、无 WakeLock、无 KEEP_SCREEN_ON（已用 dumpsys 核对）
- Readium 的链接 / 选区颜色改成纯黑白（`RsProperties`）
- 功耗：设备的 batterystats 给不出分应用数据（电池模型是占位值），没法和系统阅读器做 1.3× 对照，只能测 CPU 时间：
  停在一页上 30s ≈ 50ms；翻一页 ≈ 0.57s（app 进程，含进程内的 Chromium 合成）+ 0.35s（WebView 渲染进程），基本全是 Readium/WebView 的开销


### Baseline profile（2026-10-24）
- 为什么：装机包的 dexopt 只有 `verify` 级，所有代码在 4 个 A55 小核上解释 / JIT 跑，冷启动 Fully drawn ≈ 0.90s。
  全量 AOT（`compile -m speed`）反而让 Displayed 慢 110ms（18.6MB odex 要从 eMMC 换页进来），speed-profile 才是对的：
  同一个 release 包，verify ≈ 0.84–0.97s → speed-profile ≈ 0.62–0.76s（6 次中位数 0.90 → 0.72s），odex 5.9MB（只编 profile 里的 1.25 万个方法）；
  顺带没有了整个会话里后台 JIT 的 CPU
- 文件：`app/src/main/baseline-prof.txt`（3.5 万条，app 自己 2600 多条，其余是 Compose / 协程 / Room；2026-12-29 重采），打 release 时 R8 按源码签名
  改写成混淆名（被内联掉的自然没有，剩 1.1 万条），再压成 `assets/dexopt/baseline.prof`（zlib，只有 9KB，**不是没打进去**）；`profileinstaller` 在首启后把它写进 ART
- **12-29 重采**（speed-profile 编译后各 7 轮，中位数）：《老人与海》开书 626 → 499ms，点词弹小窗的 CPU 280 → 120ms，冷启动持平（≈ 0.55s），odex 6.3 → 7.9MB。
  两处老问题一起改了，否则重采等于白采（先照旧流程采过一版，数字纹丝不动）：
  - benchmark 包原来只关混淆、没关优化：R8 把参数类型收窄（`Composer` → `ComposerImpl`）、合并类，采到的签名 release 打包时对不上，被**静默丢掉**
    （自家 889 个方法丢了 292 个，查词 / 脚注小窗、面板这些 Composable 全在里面）→ `benchmark-rules.pro` 加 `-dontoptimize`
  - speed-profile **只编译标 `H` 的方法**，小窗、面板采集时只跑过一两次，标的是 `P` → 整理脚本把自家方法全标 `H`
  - 核对有没有丢：`app/build/intermediates/r8_art_profile/release/minifyReleaseWithR8/baseline-prof.txt` 是 R8 改写后的结果
- **怎么重采**（改动大了——新页面、换引擎——就重采；手改没意义）。没有 Android Studio，所以不用 Macrobenchmark 模块，走 ART 自己的 profile：
  1. `./gradlew :app:assembleBenchmark` → `adb install -r app/build/outputs/apk/benchmark/app-benchmark.apk`
     （`benchmark` 构建类型 = release + `benchmark-rules.pro` 的 `-dontobfuscate -dontoptimize`；从 release 包采到的是混淆名，映射不回去）
  2. 真机走一遍：冷启动几次、书架翻屏 / 长按菜单 / 搜索 / 设置 / 统计、文字书开书 + 翻页 + 工具条 + 面板 + 目录 / 划线 + 查词 / 脚注、漫画进套 + 开卷 + 翻页 + 续下一卷（翻页用音量键，坐标见上）。
     会动进度、时长、划线：先 force-stop 后 pull `databases/library.db*` 和 `files/datastore/`，采完推回去（chown / chmod 见「阅读时长」）
  3. `adb shell am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE -n dev.zhenlong.reader/androidx.profileinstaller.ProfileInstallReceiver`
     让 ART 立刻落盘（不发的话要前台跑够久才写；每次 6 秒就 force-stop 的话 profile 永远是空的）
  4. `adb shell cmd package dump-profiles --dump-classes-and-methods dev.zhenlong.reader`，
     `adb pull /data/misc/profman/dev.zhenlong.reader-primary.prof.txt`，再 `python3 tools/make_baseline_prof.py <那个文件>` 写回 `baseline-prof.txt`
- **验收**：`adb install` 之后 dexopt 仍是 `verify`，要等系统夜间 bg-dexopt 才会按 profile 编；立刻看效果用
  `adb shell cmd package compile -m speed-profile -f dev.zhenlong.reader`（`dumpsys package dexopt` 看 status），再量 `Fully drawn`。
  `cmd package compile --reset` 回到 verify
- **坑（2026-12-10）**：装完**立刻** compile 的话 profile 还是空的（profileinstaller 要等 app 启动后才写），结果仍是 `verify`、代码全在解释器里跑，
  量出来的数没有意义（《情人》开书 2.3s vs 编译后 0.37s，jsoup 慢 3 倍）。正确顺序：装 → 启动一次等几秒 →
  `am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n dev.zhenlong.reader/androidx.profileinstaller.ProfileInstallReceiver` → compile → 确认 status=speed-profile。
  重采**不用**手动合并旧文件：benchmark 包自带旧 profile，dump 出来已经含着；类和方法不在了的会自动掉队

### 原生文字引擎（`reader/text/`，2026-09-17，用户反馈文字书开书 3–4s 之后）
- **文字书默认不再走 Readium / WebView**。真机录屏实测《Apple in China》：白屏到出字 3.9s（第二次 3.1s）→ **0.6s（第二次 0.2–0.4s）**；
  每翻一页 CPU ≈ 920ms → ≈ 60ms；阅读中内存 ≈ 160MB → ≈ 48MB。WebView 这条路试过的上限：去掉 9MB 自定义字体省 0.85s、只加载当前章省 0.4s，
  单章自己仍要 ≈ 1s，到不了「快」
- 结构：`ChapterParser`（jsoup 走 DOM → 带 span 的文字；只认结构：标题 / 段落 / 强调 / 列表 / 引用 / 图片 / 链接，**不认出版商 CSS**）
  → `ChapterLayout`（一章一个 StaticLayout，按行高分页；标题不落页底；`PictureSpan` 大图独占一行缩到版心、小图随文）
  → `TextEngine`（单循环朝最新目标干活；章内翻页同步换页号，跨章才排版，所以下一章提前排好；最多留 3 章；图片在翻到前解码）
  → `NativeTextReader`（Compose Canvas 直接画）
- **段距**（用户 2026-11-06）= 行间空白（行高 − 字号）× 1.5，随行距滑块等比变：`ChapterParser.block()` 给块结尾的换行挂 `ParagraphBreak`（`<br>` 不挂），
  `ChapterLayout` 用一个 `LineHeightSpan`（`LineMetrics`）给段末行加行底；标题上下的零宽空行、有大图的行（图贴行底画）不加；
  分页 / `topInset` 用 `contentBottom()`（行底减段距），段尾那截空白不算内容。只改 span、不改字符，划线 / 进度偏移不受影响
- 细节：行距滑块是 CSS 含义（字号 × 倍数），StaticLayout 的倍数乘的是字体自然行高，要换算；源码里两个汉字间的**换行**不产生空格（真空格保留）；
  段首全角空格去掉、统一用两字缩进；每章一支自己的 TextPaint（后台排版和主线程绘制并发）；自定义字体用 `Typeface.Builder(fd)` 直接映射，22MB 也不慢
- **开书性能**（2026-12-10，真机 speed-profile 编译后量，`Reader: first page in`）：
  - `ChapterParser` 先写 StringBuilder、span 另记（`SpanList`），最后一次性建 SpannableStringBuilder。逐字往 SpannableStringBuilder 里 append 是平方级
    （每改一个字都要过一遍已有 span）：《情人》单章 5.7 万字解析 1.44s → 0.12s，《老人与海》72×。改写时在真机上对 9 本书 444 章逐章比对了文字 / span（类型、位置、顺序）/ 锚点，全部一致
  - 长章节**先排一截**：`ChapterLayout(upTo, from, pageStart, firstPage, knownPages)` 只排 [from, upTo)，末尾两页不算数（StaticLayout 末行不加行距，会影响分界）；
    显示后 `TextEngine.complete()` 在后台排整章，下次翻页换过去（分页逐页核对过一致）。章首 / 跳目录：只排到目标之后 5 页
  - 续读：存进度时 locator 多存 `locations.page = {layout, index, count}`（`PageHint`：参数指纹、本章第几页、共几页）。参数没变就从读到的那页所在段排起，
    页号 / 总页数直接用存的，不用排前面的部分。指纹含 `LAYOUT_VERSION`（`ReaderHostViewModel`）——**改了解析 / 排版 / 分页的输出就加一**，否则旧提示会把页号算错
  - 结果：《情人》读到第 73 页续读 2.07s → 0.36s；小章节（几千字）≈ 0.3s 不变——剩下的是一堆零碎固定开销（SAF 开文件 ≈ 50ms、界面测版心 ≈ 60ms、
    首次排版按字形从 FreeType 取度量；试过开书时并行预热排版，没用，撤了）。章内插图读尺寸 ≈ 0.3ms/张，不值得优化
  - 已知：没有页号提示时（升级后第一次 / 改了字号后跳到长章节）总页数先按已排部分的密度估，整章排完后的下一页会校正（《老人与海》154 → 127）
- 版心不「偏上」（用户 2026-09-17 反馈）：整页文字多出来的那不到一行的空白上下均分（`ChapterLayout.topInset`），只有一张图的页垂直居中，
  章末半页照常顶着上沿；下留白 = 上留白 − 页脚高 + 6dp（`bottomMarginDp`，页脚算进下边距里），原版模式共用
- 进度存 `locatorJson`，Readium 兼容格式外加 `locations.charOffset`（精确到字）；改字号 / 边距后保持「读到的那个字」不动，而不是页号
- 正文链接可点（注号弹小窗，其余跳过去），返回键回到来处；手势是 `NativeTextReader` 里一个自写的 `awaitEachGesture`（点 / 滑 / 长按选字 / 拖把手），不要再叠 detectXxx
- **粗细**（2026-09-19 用户要求）：工具条「粗细」滑块 7 档，`ReaderStyle.fontWeightStep` → `emboldenEm`（0.01em/档，最高 0.06em ≈ 粗体）。
  实现是**描边加粗**（`ChapterLayout.draw` 把画笔设成 `FILL_AND_STROKE`、strokeWidth = em × 字号），任何字体都有效（系统中文字体多半只有一个字重，
  `Typeface.create(weight)` 只能给假粗体、不能分档）；描边不改字距，所以画的时候才设、**不重排**、不进 `TextParams`。
  「原版」模式不做：Readium 3.3.0 的 `EpubPreferences.fontWeight` 是空实现（`UserProperties` 不输出 `--USER__fontWeight`，自带 ReadiumCSS 也没规则），
  要做只能靠覆盖 assets 里的 ReadiumCSS-after.css + 每章注入 JS，会多刷一次屏，不值；原版模式的工具条不显示「粗细」
- **排版规则**（用户 2026-12-15：中文参考 W3C clreq，英文参考 Bringhurst《The Elements of Typographic Style》）。测试书 `/sdcard/Books/TypeTest.epub`（书架上叫「排版测试」，
  第一章中文各种标点 / 中西混排、第二章英文；生成脚本没入库）。纯函数在 `text/Typography.kt`（有单测）：
  - **中文串用 CJK 字体排**（`CjkRun`，MetricAffectingSpan）：`Typography.cjkRuns` 认出汉字 / 假名 / 全角标点，以及**夹在中文里的歧义标点**（‘’“”—…）——
    Roboto 里它们是窄的、偏在一边的西文形；段落大半是中文时段首引号也算。字体是 `SystemFonts` 里按书的语言挑的 Noto CJK 那一面
    （zh-Hans / Hant / ja / ko 的标点位置各不同；`TextRunShaper.getFont` 给的 ttc 序号是错的，别用）；用户字体本身的引号已经全宽就不套；用户字体自己有汉字（`ownsHan`：「永」的字形来自 fd 载入的字体）也不套——霞鹜文楷的引号是窄的，12-15 之前因此整串换成了 Noto，选了等于没选
  - **标点挤压**：Android 14 的 Minikin 默认就开 `chws`（「。」」相邻只占 1.5 字）。**不要**再显式设 `fontFeatureSettings="chws"`：每次量字都要重新解析，排版慢 3 倍
  - **中西文间距**（clreq 3.2.1）：汉字和西文字母 / 数字直接相邻时补 1/4 字（`HanGap`，ReplacementSpan 加在汉字两侧，**不改字符**）；已有空格、标点、全角字母、上下标不补；行首行尾的朝外那半边挪掉
  - **两端对齐全在画的时候做**（`ChapterLayout.planJustification`）：StaticLayout 用 `JUSTIFICATION_MODE_NONE`——开 INTER_WORD 的话断行允许把空格压到 2/3，
    它宁可把一行压得词粘在一起也不断字（《老人与海》）。断行时空格先收窄 0.05em（`WORD_SHRINK_EM`，≈ 词距下限 80%，同 InDesign 默认），画的时候每行补回：
    有中文字的行把空白摊在字与字之间（`CjkRun.spacing` 画时设 letterSpacing，只加在中文串上，西文词内不加字距）+ 空格；纯西文行只拉空格（画笔 wordSpacing）；
    段末行空格还原成正常宽度。行首（非段首）的全角开括号 / 前引号收掉左半格（clreq 行首挤压；只收字形左边真空着的部分、至多半格——文楷的引号窄且贴左，按半格收会被版心裁掉）。`drawnX` / `hit` 按同一方案换算坐标（划线、选字）
  - 画笔要 `LINEAR_TEXT_FLAG | SUBPIXEL_TEXT_FLAG`：否则 Minikin 把字距、字宽取整到像素，拉过的行会把空格吃没
  - 行高：CJK 字体的 ascent/descent 比 Roboto 大，`LineMetrics`（LineHeightSpan，取代原来的 ParagraphGap）把每行统一成基础画笔的度量再加段距——**行距不因中文字体变**
  - **避头尾**：中文章节 `LineBreakConfig.LINE_BREAK_STYLE_STRICT`（API 33+）
  - **断字**：`HYPHENATION_FREQUENCY_FULL`，画笔语言 = 书的 `dc:language`（`EpubSpine.language`；zh / ja / und 等退回 en-US）。中文章节 locale 列表中文在前、西文章节西文在前
  - **缩进**（Bringhurst 2.3.2）：中文段 2 字；西文段 1em，标题后第一段齐头（`afterHeading`）
  - **孤行寡行**（Bringhurst 2.4.8–9）：段尾一行不单独落在页首（从上一页挪一行下来，上一页至少留 2 行），段首一行不单独留在页底（`keepTogether`）；
    缩短了的页 `topInset` 按整页算，版心上沿不跳
  - **上下标**（`ScriptSpan`）：0.7 倍，基线挪动不超出正文行的上下沿——每行按行裁剪着画，出界的部分会在邻行按邻行的字距再画一遍（成串小撇，《祈祷落幕时》）。
    超过 6 个字的 `<sup>/<sub>` 是出版商拿来排的夹注，按 0.8 倍小字排在基线上
  - 开书性能（speed-profile 编译后，《情人》续读）：0.32–0.36s，和改之前持平；这批新代码已采进 baseline profile（12-15 重采合并）
- **停顿和引用块**（用户 2026-12-29）：都只垫行高、**不加字符**（`BreathingSpace` 挂在段末换行上，`LineMetrics` 垫进行底、分页时不算内容），划线 / 进度偏移不变；规则在 `ChapterParser.breathe()`
  - `<hr>` = 段距之外再空一行，后面的西文首段齐头。紧跟着一行花饰（「—」「* * *」，`Typography.isOrnament`）的，花饰居中、上下各半行（《How to Do Nothing》每处都是这种）。
    书库里的 `<hr>` 多数其实是正文和章末注释的分隔。停顿正好落在换页处时看不出来（页首不留空，版心上沿不跳）
  - `<blockquote>`：和正文之间上下各多半行；块内**所有段**都不缩首行（只收首段的话诗句、署名这些短行会参差，《独裁者手册》引莎士比亚）。
    引用块挨着引用块不加空白：calibre 的书会把目录每一行都包成 `<blockquote>`（《晚年所思》连着 85 个）
  - 挨着标题的都不加（标题上下本来就空一行）
- 已知取舍：表格压成一行一行的文字；竖排、内嵌字体、复杂 CSS 不还原——这类书切「原版」
- **三种模式**（版式面板最后一行「模式：文字 原版 漫画」——用户 2026-12-09 从工具条顶栏右侧收进来，几乎不用；`BookKind.WEB` 只出现在 `kindOverride`）：文字 = 原生；原版 = Readium（慢，还原出版商版式）；漫画 = 直读。
  切换时从同一章、同一进度接着读

### 划线 / 电量 / 作者（用户 2026-11-02，SPEC 原列「批注、高亮」为一期不做）
- **划线只在原生「文字」模式**（原版 / 漫画不做）。仿 Kobo 4 色荧光底：黄 / 青 / 紫 / 绿，色值比观感浓得多（彩膜压淡一半左右；第一版粉彩色真机上偏淡）（`Highlights.kt` 的 `HighlightColors`，库里存序号）。
  长按选词（ICU 分词）→ 按住拖动扩展（汉字逐字、其余按词）→ 松手弹颜色条；松手后两端有把手可再调；长按已有划线 = 改色 / 删除。
  **点按仍是翻页**（查过的词除外，见「查词」）（用户左右手点两侧翻页），选区不跨页，翻页 / 重排即作废
- 存储：Room `Highlight` 表（DB v3，`MIGRATION_2_3`），按章节文档路径 + `ChapterParser` 输出的字符偏移记——**改 ChapterParser 的输出会让划线错位**（和进度 charOffset 同理）。
  删书不删划线（书回来 id 不变）
- 目录页顶上「目录 | 划线」页签，按书中顺序列摘录，点了跳过去。书里有查过的词时多出第三个页签「生词」（用户 2026-12-30：混在一起会把划线淹没）：一词一行（同目录行高），行尾淡写章名
- **导出文本**（用户 2026-11-03）：所有书的划线统一写进书库根目录的 `Marginalia.txt`（`HighlightExport`，UTF-8；11-03 第一版叫「墨案划线.txt」，见到旧名会自动改名）。库是真源，
  每次划线 / 改色 / 删除后 1.5s 内整份重写（内容没变不写；启动 3s 后才开始订阅，不和冷启动抢 IO）。格式：文件头说明 →
  按最近划线的书在前，一本一段（「《书名》」/ 作者 / 文件名，上下各一道 ═ 线）→ 每条「[yyyy-MM-dd HH:mm:ss] 【颜色】 章名」+ 摘录，空行分隔。
  章名来自 DB v4 的 `Highlight.chapterTitle`（`MIGRATION_3_4` 加列，划线时写入；之前的划线没有章名）。
  写入要 SAF **写授权**：`setLibraryRoot` 现在拿 READ|WRITE；老安装只有读，写失败时搜索框里提示重新选择（真机已走过一遍）
- 坑：划线底色**必须和字分两层 Canvas**（`ChapterLayout.drawMarks` 在下、`draw` 在上）。同一个 Canvas 里先 drawRect 再画描边加粗的字，HWUI 画出的整页字会细一档（画笔设置没变，截图对比确认）
- 点了颜色 / 删除时先按改好的样子画（`pendingEdit`），等库里回来再换真数据：否则墨水屏多刷一次没划线的页
- 页眉页脚（用户 2026-12-06，取代 11-26 的小图标版）：左上章名、左下时间、右下全书「页/总页」，**无图标、无电量、无百分比**；离屏幕上下缘各留 10dp（`ChromeEdgeInset`，原来贴边）。12-06 起呼出工具条时露出系统状态栏看电量，**12-15 用户撤回**（状态栏出得慢、和工具条分两次刷），阅读页始终无状态栏，阅读中看不到电量。时间跟 TIME_TICK 每分钟刷新。
  **墨色**（用户 12-29）：页眉页脚都用 `SecondaryInk`，原来漏写颜色、是纯黑
  **沉浸开关**（用户 12-15 只关页脚，**12-29 起页眉页脚一起关**）：版式面板「信息 显示 / 隐藏」（`ReaderStyle.showHeaderFooter`，存储键仍是旧名 `showFooter`；文字 / 原版共用文字那套键，漫画不显示这行）；隐藏 = 留出位置不写字，版心不动、不重排
- **作者**平时不显示，只在呼出工具条时写在书名下面一行（12sp 灰字，两行一组和返回箭头居中；用户 2026-12-23，原来并排在书名右边、基线对不齐）

### 查词（用户 2026-12-10 一期；2026-12-23 换大词典、波浪线、小窗）
- 入口：划线颜色条最前面的词典图标（顺序：查词 · 四色 · 删除，12-23 用户定；12-29 去掉中间两道竖线）（`ic_dict`，一本封面带 A 的字典；删除是垃圾桶 `ic_delete`——12-23 用户要极简，去掉了放大镜和「删除」二字）。只在原生「文字」模式，
  选区是 1–12 个汉字或 1–5 个英文单词（短语）时才出现（`Lookup.canLookUp`）
- **结果是词旁边的小窗**（`DictionaryPopup`，12-23 取代 42% 屏高的整宽面板）：白底 1px 黑框 + 尖角指着词，宽 340dp、高随释义（最高 300dp），
  优先放词下方，放不下且上方更宽裕才放上方。先在 IO 线程查好、`TextMeasurer` 排好再弹，首帧就是最终样子；释义不滚动，按整行分屏（上下滑 / 右侧提示条）。
  点小窗外面 / 返回 / 翻页 = 取消选区，小窗随之消失
- **查到了 = 词下一道淡橙波浪线，以后点一下就重看**（用户 12-23，取代「划一道黄线」）：和小窗同一帧画上（`pendingEdit`）；查不到不画。
  存成一条 `Highlight`，颜色序号 `LOOKUP_MARK` = 4（不用迁移 DB），但和划线分开列（用户 12-30）：目录页单独一个「生词」页签，`Marginalia.txt` 里列在每本书末尾（「【生词】N 个」，一行一个，去重，不写时间）。
  只标查的那一处，不标全书同一个词。点中范围 = 字形四周 6dp（`ChapterLayout.isOn`），其余地方点按仍是翻页；短按 = 看释义，长按 = 颜色条（改成划线 / 删除；`onLongPress` 要先清 `lookup`，否则选区相等、弹出来的又是小窗）。
  12-23 之前查的词是普通黄线，没有转换（和手划的黄线分不开）
- 波浪线（`ChapterLayout.drawWave`）：中线贴字形下沿、不超行底，粗细 / 起伏按字号算；画在底色之后、字之下
- 数据（`tools/build_dict.py` 生成 `assets/dict/{chinese,english}.dict`，入库；来源和许可见 `assets/dict/NOTICE.txt`，源数据不入库，下载地址在脚本开头）：
  - 中文 38 万条：单字 = pwxcoo 新华字典「基本解释」+ mapull 补；词语 / 成语 = mapull word.json（简明、简体，带出处 / 例 / 近反义）；
    它没有的、残缺的（引号剩一半、乱码）用教育部《重編國語辭典修訂本》，例句粘在释义上的（丢了冒号）两本都列、简明的在前
    （教育部的常把古义和古籍引文排在前面，「屏幕」单用它的话现代义在第二屏）。教育部的是CC BY-**ND**，**释义必须原样保留繁体**，只能换格式
  - 英文 49 万条：ECDICT 单词全收（只有「[网络]」机翻释义的不要）、短语只收常用词组成的；后面接 Open English WordNet 的英英释义 + 例句（每词性 ≤ 6 条）；
    be 的变形、缩写（mustn't、you'll）在脚本里补
  - 验收用《老人与海》：2863 个不同的词，旧词典缺 61 个，现在只剩西语词和人名（salao、espuela、Manolin）
- 格式 `SCD2`：按词头字节序排好、切成 ≈ 64KB 的块各自 zlib，文件头有每块首词。APK 里 **`noCompress`**，直接 mmap APK 里那一段：
  不解压到磁盘、不进堆，查一次 = 二分 + 解一块。APK 9.2 → 48MB，全是词典
- 查找顺序：中文 = 整个选区当一个词 → 从左到右切成词典里最长的词 + 单字；原样查不到再转简体（ICU `Traditional-Simplified`）。
  英文 = 原样 → 小写 → 去所有格 → 规则还原词尾；大写词小写也有的话两条都列（May / may）；短语第一个词可还原（gave up → give up）、不成短语就逐词查；
  连字符词先合成一个词再拆开查；没收的派生词去掉 un- / -less / -ness 等查词根（「fishless → fish」）
- 已知：新华和 mapull 的数据是网上抓的，个别例句和释义之间的冒号丢了（「得到～奖」）；`build_dict.py` 只是如实转换

### 认书、备份、跳转、脚注、下一卷（用户 2026-12-25）
- **按内容认书**：`Book.id` 是文件 URI 的 hash，改名 / 挪文件夹 / 换书库根目录后就变了。DB v8 给 Book 加 `fingerprint`（`ZipReader.fingerprint`：中央目录里所有条目的名字 + 大小 + CRC，
  不读正文；坏文件 = ""），扫描时消失的书挪进 `LostBook` 表（状态留着，不删），`finishScan` 里按 同 id → 同指纹 → （没算过指纹的）同大小 + 时间 + 书名 配对（`matchLost`，纯函数有单测），
  配上就把进度 / 划线 / 时长 / 置顶接过去；整个文件夹改名时套的置顶也跟过去。只有长按菜单里亲手删的不进 `LostBook`。
  升级后第一次启动自动增量扫一次补指纹（266 本 3.7s），之后不再触发。补指纹只 UPDATE 那一列，不整行写回（会盖掉正在读的进度）
- **备份** `MoanBackup.json`（书库根目录，`data/Backup.kt`）：和 `Marginalia.txt` 同一时机整份重写；空的绝不写。库里一点阅读记录都没有时（重装 / 换设备），扫描开头自动读回来，先进 `LostBook` 再按上面的规则接到书上。
  真机用空库模拟过：恢复后和原库逐行一致。读不懂的备份改名挪开，不覆盖
- **返回来处**（`JumpTrail`）：目录 / 进度条 / 划线列表 / 链接都算跳，返回键一步步退回；跳过去连翻 5 页就作废。文字在 `TextEngine.jump`，漫画在 `ReaderHostViewModel.jump`；原版模式不做
- **目录**用自己的 `EpubMetaParser.parseStructure`（开书时已解析好，带层级 / 锚点），不再点开时用 Readium 重新解析——以前先出空白页再出列表，刷两次。
  从目录页跳转时目录一直盖到新页排好、同一帧换过去（`jumpingFrom`）；正文没出来前不写页脚。都是为了只刷一次屏，录屏核对过
- **脚注小窗**（`text/Footnotes.kt` + `NotePopup`，和查词共用 `WordPopup`）：注号 = 段落**中间**的短链接（[1]、〔二〕、(1)、*、小图），注释那头的回链总在段落**开头**，凭这个区分；
  指着的不像注释就照旧跳过去。点按放宽 10dp。用户 19 本书里抽查 1762 处全部取对。只有文字模式有
- **下一卷**：一套里最后一页再往后翻 = 开下一卷（`Library.volumeAfter`，移出书架的跳过），读过一半的续读、早读完的从头；返回键仍回书架。
  换卷时新旧两个阅读页会短暂同时在，所以音量键（`takePageKeys / releasePageKeys`）、状态栏（`immersivePages`）、计时（`stop(of)`）都只收回自己的
- **按主页键 = 系统 0.1 秒内强制停掉墨案**（logcat `zxh_clear`，系统的清理名单）。进度和时长赶得上写库（测过），1.5s 防抖的导出 / 备份赶不上，靠下次启动 3s 后补写。
  12-25 用户已把墨案移出名单：按主页键后进程还在，点图标直接回到正在读的那一页（真机测过）。重装系统 / 换设备后要重新设
  **12-30 实测墨案又在名单里**（logcat `zxh_clear: blackList = [… "dev.zhenlong.reader"]`，按主页键后进程没了），原因未查明，已告知用户。
  写真机脚本时注意：`am force-stop` 之后隔 2 秒再 `am start`。强停会让桌面回前台、触发同一次清理，立刻启动的话 5 次里有 3 次新进程被一起杀掉，不是 app 崩溃

### 阅读时长（用户 2026-12-09）
- 规则（KOReader 式）：只在阅读页前台计（`ReaderScreen` 的 `LifecycleStartEffect`，熄屏 / 切后台 / 离开即停）；时长 = 相邻两次操作的间隔之和，每段封顶 5 分钟。
  打点只在 `MainActivity.dispatchTouchEvent`（DOWN）/ `dispatchKeyEvent` 一处，三种模式都覆盖，不碰渲染器
- `reader/ReadingClock.kt` 纯内存（单调时钟），停表时才写一次库；Room DB v6 `ReadingDay(bookId, day=epochDay, seconds)`（`MIGRATION_5_6`），同书同天累加；删书不删时长
- 汇总 `data/ReadingStats.kt`（周期区间 / 每天 / 每本 / 热力档位，纯函数有单测），`ReaderApp.readingStats` 常驻、等书库加载完才查
- **只在一个地方看**（用户定：工具条、长按菜单里的时长试过、撤了，太散）：书架搜索框右端的图标 →「阅读统计」（`ui/StatsScreen.kt`）。
  **12-30 参考微信读书改版**（用户：彩墨屏不用那么单调；取代之前的灰阶热力图 / 黑柱）：
  - 顶栏「周 月 年 总」；「‹ 周期 ›」或整页左右滑翻周期（换视图时回到今天所在的那一段）。往下：总时长大字 → 日均 + 比上一周期 → 阅读天数 / 读过 / 读完 / 划线 → 图 → 书单（封面 + 浅蓝横条，长短 = 时长），
    点一本进 `BookStatsScreen`（封面、累计、天数、读到几成、最近 + 这本书的年图）
  - 图在 `ui/StatsCharts.kt`：蓝柱，最久的一根橙色，上面一行字说是哪天、多久；点别的柱就说那一根。≤ 12 根把数写在柱顶，更多才画右侧刻度。
    月 / 年右上角图标换成日历 / 热力图（一次只画一种，同一份数据不画两遍）。「总」按记录长短自动按天（≤ 40 天）/ 按月（≤ 18 个月）/ 按年（`chartBuckets`）
  - 口径：日均只摊到开始记录（12-09）之后、已经过去的日子；周期没过完时和上一周期**同样多的天数**比（「比上周同期」），上一周期没记全就不比；
    读完 = 进度 ≥ 97%（`FINISHED_PROGRESS`，末尾几页常是版权页）且最后一次读在这段时间里——没有单独存读完日期，读完后又翻开会算到后来那次；划线不含查过的词，「总」数全部（划线比计时早）
  - 颜色都在 InkTheme（`StatsBlue` / `StatsOrange` / `StatsTint` / `HeatLevels` 蓝色 4 档，阈值仍是 15 分 / 半小时 / 1 小时）；最浅一档对白底 2:1，再浅彩膜上就是白
  - 只刷一次屏：换视图 / 周期前先把书单头一屏的小封面读进内存（`preloadStatsCovers`，`statsCoverRequest` 预读和显示同一个请求），从书架进来前也是。录屏核对过，8 种操作各 1 帧
- `Marginalia.txt` 每本书段头「阅读时长：…」（只有有划线的书）
- 真机测试要开某本书：`input text` 会经过中文输入法、搜不了；改测试库的 `lastOpenedAt`（去掉置顶、套内的书把 seriesId 设 null）让它排到书架第一格再点。测前备份 databases + datastore，测完恢复并核对
- 真机看效果：adb shell 是 root 但没有 sqlite3 → force-stop 后 pull `library.db*`，本机 sqlite3 插假数据、`wal_checkpoint(TRUNCATE)`，push 回去删 -wal/-shm、chown/chmod 660；看完按记下的 (bookId, day) 删掉

### 文字 / 漫画模式（M3）
- 阅读页入口是 `ReaderHostViewModel` + `ReaderScreen`：开 ZIP、用自己的 OPF 解析拿阅读顺序（`EpubMetaParser.parseSpine`，几十毫秒）、判定模式，
  再选渲染器：**漫画 → `MangaReader`**（`MangaSession` 从 ZIP 找到每页 XHTML 引用的那张图直接解码，Compose `Image` 显示；
  当前页 ±1 预解码、最多留 3 页；非图片页退化成纯文字）；**文字 → `TextReader`**（Readium，`ReaderViewModel` 用到时才创建）
- 为什么漫画不走 Readium：WebView 要初始化 + 同时加载前后三页大图，回调「首页就绪」之后图片还要再解码上屏，真机录屏是 2.5s+；直读就是一次 JPEG 解码
- **双指放大**（用户 2026-11-04）：`MangaReader` 一个 `awaitEachGesture` 判定点 / 滑 / 捏 / 拖；1–4 倍跟手（`graphicsLayer`，不重新解码——图本来就按不小于版心解码），
  放大时单指拖 = 平移（限在图超出版心的范围内）、不翻页（横向没超出版心时明显的横滑照常翻页），点两侧照常翻页；
  翻页或缩回 1 倍即复原——复原在组合里当场做，不用 LaunchedEffect（否则新页先按旧倍数画一帧、多刷一次屏）；没有图的页不响应捏合
- 漫画的目录：目录项 → 章节文档 → 页码
- **彩页补色**（用户 2026-12-30，`scan/InkTone.kt`）：漫画彩页和文字模式里的彩图解码后套封面那套参数（饱和度 1.25、γ0.85），补回系统和彩膜压掉的亮度；原版模式不做。
  黑白图一个像素都不动（同一页前后截图逐字节相同）：抽样 64×64，≥ 2% 的像素色差 > 48 才算彩图——真书抽查，黑白页色差全是 0，发黄的扫描页只有二三十。
  彩页开书第一页多 ≈ 60ms（speed-profile 编译后 215 → 275ms），翻页时前后页已经备好。`baseline-prof.txt` 末尾的 InkTone 三行是手加的通配规则，重采后它会被正常采到
- 两种渲染器都同时写 `locatorJson` 和 `pageIndex`（章节序号），来回切模式能从同一处接着读
- 判定在**开书时**做（规则同 SPEC §6：固定版式，或抽样 12 个章节 ≥ 90% 是「一页一图」），结果写回 `Book.kind`；
  不在扫描时做——书架用不到 kind，而给 500 本 70MB 的书补判定要全部重扫。`MangaDetector` 是纯函数，有单测
- 量开书时间要看**录屏的帧时间戳**（`scratchpad` 里的 opentime 做法：screenrecord + `mpdecimate,showinfo`），不要只信 Readium 的回调——回调比真正上屏早很多
- 模式切换在版式面板最后一行（原在工具条顶栏右侧），当前模式加下划线；手动切换写 `Book.kindOverride`，按书记住
- 两套偏好：DataStore 里漫画的键带 `manga.` 前缀（`Settings.readerStyle` / `mangaStyle`）。漫画默认四边零留白；漫画模式**不显示页脚**（页数在工具条顶栏看；阅读页里没有时间 / 电量），
  底栏只有「目录 / 版式」，版式里没有行距
- 左右边距档位从 0 起（0 给漫画铺满用）。旧键 `marginStep` 是从 0.25 起的，读旧值时 +1，新键叫 `hMarginStep`

### 翻页与页码（用户 2026-09-17 指定，覆盖 SPEC §5.4）
- 点**左右两侧 1/3 都是下一页**（用户左右手交替单手拿），上一页靠右滑；中间 1/3 呼出工具条。音量键不变
- 页脚右侧是**全书**的「当前页/总页数 · 百分比」（百分比 = 页/总页，用户 2026-10-29 加的；和书架进度同源），是估算：`PageEstimator`——翻到过的章用真实页数，其余按字节数比例估，至少 1 页；
  改排版后 `reset()`。漫画一章一图所以是精确的；文字书随阅读逐步校准，总页数可能小幅跳动。真分页要把每章都排一遍，太慢，不做


### 阅读器（M2）
- 代码在 `reader/`：`ReaderViewModel`（开书 / 存进度）、`ReaderScreen`（Fragment 宿主 + 工具条 overlay）、`TocScreen`、`ZipContainer`、`SwipeInterceptLayout`
- Readium 版本卡在 **3.3.0**：3.4.0 用 Kotlin 2.4 编译，本工程的 Kotlin 2.2 编译器读不了它的元数据。升 Readium 要先升 Kotlin / KSP
- `ZipContainer` 把 `ZipReader` 接成 Readium 的 `Container`：不走 Readium 自带的 content:// 支持（每次区间读都重新开流 skip，很慢）
- 手势：`SwipeInterceptLayout` 在父层截走所有拖动，WebView 收不到 MOVE → 没有跟手滚动；点按照常交给 Readium（`InputListener.onTap`）
- 音量键在 `MainActivity.dispatchKeyEvent` 拦（焦点在 WebView 上，`onKeyDown` 太晚）；同时认 PAGE_UP/DOWN、DPAD 左右。无开关（见上）
- **章名在左上角页眉**（用户 2026-10-29 指定，原来在页脚中间）：`PageHeader`，只有原生文字模式有（目录标题）；高度和页脚一样 22dp，
  `topMarginDp` 把它算进上边距（和 `bottomMarginDp` 对称），版心仍在正中。点链接时要先减掉页眉高再算版心坐标。原版 / 漫画模式没有页眉
- 页脚「页/总页」来自 `PaginationListener`；改排版后的重排不触发它，用一段 JS 向 WebView 重新问一次
- **用户字体**（2026-09-17 用户要求，超出 SPEC「一期不做字体导入」）：字体面板末项经 SAF 授权一个字体文件夹（选择器默认落在 `/sdcard/Fonts`；
  按路径直接读需要 `MANAGE_EXTERNAL_STORAGE`，SPEC 禁止）。`reader/Fonts.kt`：`FontContainer` 把字体伪装成书内资源挂在
  `https://readium_package/__reader_font/…`（Readium 只肯从 APK assets 或书本身供文件），直接从 SAF 流式读、不复制。
  @font-face 全部声明、惰性加载；声明在渲染器创建时定死，所以字体列表变化会重建一次 Fragment（从 `vm.lastLocator` 接着读）。
  改书库目录时只释放旧书库的授权，不能动字体文件夹的授权
- **底栏归组**（用户 2026-11-01）：左「目录」，右「字体」「版式」（`ic_toc` / `ic_type` / `ic_layout`，自绘 24dp 1.5 描边）；
  11-03 起**只有图标、不写字**，打开着的面板在图标下画一道 16dp 短横线。
  字体面板 = 字体方块 · 字号 · 粗细，**一层调完**（用户 2026-12-06 取消了二级字体列表）；版式面板 = 行距 · 左右 · 上下 · 信息 · 模式。`Panel` 只剩 `TYPE / LAYOUT`。
  **字体方块**（`FontGrid`，11-03 参考微信读书）：三列（48dp 高、8dp 间距、圆角 8dp、#999 细边，选中 2dp 黑边），每块**用该字体本身**写出字体名；
  **只列字体文件夹里的字体**（用户 2026-12-15：「系统字体」不占格子，只在没选 / 文件不在时兜底；`ReaderFont` 枚举已删，旧的 `fontFamily=SYSTEM` 读出来 = 没选；12-23 给中文书加过一块「系统字体」，当天又撤了）。
  方块上面没有标题行（用户 2026-12-30 去掉「Font」+ 文件夹图标）；**再点一次选中的 = 取消，退回系统字体**；文件夹没授权时整块只有「选择字体文件夹…」。
  **每次打开字体面板重读字体文件夹**（`refreshFonts`，列表没变不动，免得原版模式重建渲染器），新放的字体不用重开书。
  **中文书 / 西文书各一个字体**（`ReaderStyle.cjkFont`（沿用旧键 `customFont`）/ `latinFont`，`fontFor(cjkBook)`）：`isCjkBook` = dc:language 是中日韩，或书名里有汉字 / 假名（不少中文 EPUB 的 language 缺失或误标 en）；开书时定在 `ReaderHostViewModel.cjkBook`，原版模式同用。
  **字号也分中文书 / 西文书**（用户 2026-12-21）：`fontSizeStep`（沿用旧键，中文）/ `latinFontSizeStep`，`fontSizeStepFor(cjkBook)`；西文键没存过时沿用旧字号。
  **中文书只列有汉字的字体、西文书只列没有的**（用户 2026-12-23，`fontHasCjk` 查 cmap）；中文名去掉「_GBK」「 GB 屏幕阅读版」这类后缀（`shortFontName`，撞名才写全名）。
  名字读字体文件 name 表的家族名（`readFontFamilyName`：ID 16 > 1 > 4，中文 > 英文；如 FZPingXYSK.TTF →「方正屏显雅宋」），
  `FontNames` 进程内缓存名字和 Typeface，**只在打开字体面板时按屏在 IO 线程读**（不进开书路径）。一屏 2 行 6 块，多了上下滑整屏分页 + 右侧滚动条
  滑块左侧灰标签，两端是示意（字号大小 A、粗细细 / 粗 A、行距紧 / 松、页边窄 / 宽图标），已选段画粗线
- **字号 / 行距 / 边距都是离散滑块**（用户要求；SPEC 原为 8 档按钮 + 三选一）：字号 12 档（0.8–2.2）、行距 13 档（1.0–2.2）、
  左右边距 12 档（Readium `pageMargins` 0.25–3.0）、上下边距 9 档（0–64dp，默认 24dp）。`StepSlider` 拖动时只动滑块，松手才提交、正文只重排一次
- **上下边距**不是 Readium 的设置（它没有），而是 Compose 给 WebView 容器加的 padding（上 = v，下 = v/2，下面还有页脚）；容器变尺寸后 Readium 会自己重新分页
- **页脚**（用户指定，覆盖 SPEC 的「页数左 / 百分比右」）：左 = 系统时间（监听 `ACTION_TIME_TICK`，不自己起定时器），右 = 当前页/本章页数。
  全书百分比已去掉（`BookProgress` 插值逻辑一并删除，需要时从这条记录重做：章起点 totalProgression + 章内 progression × 本章占比）
- 首页就位前盖一层白：Readium 会先亮出章首再滚到上次位置，不盖的话墨水屏刷两次
- `MainActivity.onCreate` 传 `super.onCreate(null)`：不恢复旧状态，否则进程被杀后 FragmentManager 会在书没打开时重建 Readium Fragment 而崩。代价是回到书架
- `ReaderApp.library` 用 `WhileSubscribed`：阅读时翻页写进度不会触发整库重排
- 试过启动后预热 WebView：首次开书快 0.4s，但书架常驻内存 39MB → 114MB（逼近 §9 的 120MB），已撤
- **目录页**（用户 2026-11-03）：17sp、行高 42dp 起（一屏放几行定了之后余量均分，列表铺到页脚）。打开时翻到当前读到的那一项所在的屏、那一项加粗
  （`currentTocIndex`：位置 ≤ 当前页首的最后一项；原生文字模式用当前章的锚点偏移精确到节，原版 / 漫画只到章，同章多项取第一项）
  行尾淡写**起始页码**（用户 2026-12-29，`tocStartPages`，13sp 灰）：和页脚、进度条同一套估算，所以会随阅读校准。同一章里的各节只有排好版的章（当前章和相邻章）知道在哪一页，
  其余只有第一项写章首页码、后面的空着；一页一条目录的漫画（「第 001 頁」）不写。打开目录时算一次，停在目录页时不变
  底部是**全书进度条**（用户 2026-12-15，没目录的书如《老人与海》靠它快速翻；`TocScreen.PageSeekBar`，只在「目录」页签）：拖动只改滑块和「页/总页」，松手跳过去、关目录。
  **划线标在轨道上方**（用户 2026-12-30）：4dp × 10dp 的小块，用划线自己的颜色，挤在一起的合成一块、取最多的那种颜色；查过的词不标。点在小块 10dp 之内 = 准确跳到那条划线（不经页码估算），拖动不吸附。
  位置 `TextEngine.bookPageOf`：没排过的章按已排章的「每字节多少字」折算，只会错在本章之内。只有文字模式有
  页号 → 位置是 `PageEstimator.seek`（`locate` 的反函数，有单测）：排好的章按真实分页，没排过的按章内字数比例（`Spot.Progression`）；漫画精确到页；原版用 Readium locator 的 progression。总页数是估算，落点可能差几页
- 测试用长文本书：`reader-test/LongText.epub`（搜 `longtext`），14 章 + 嵌套目录

### 书架（M1）

- **12-26 / 12-28 改版（下面更早的条目和这里冲突的，以这里为准）**：
  - 12-26 实体书架样式：**3 列 × 3 行**，每行一块搁板，封面按原书比例（高/宽 1.2–1.5，不再统一裁 2:3）画成有厚度的书；主书架只有封面，不写书名、不画进度（进度只给读屏念），
    套内 / 搜索仍写书名。缩略图 `THUMB_VERSION` 8
  - 12-28 **左右滑翻屏**（左滑下一屏，和阅读页一致；主书架、套内、搜索同一个 `PagedGrid`，都一样），底部**圆点** `PageDots`（实心 = 当前，空心 = 其它；试过黑 / 灰短横线，用户看过真机后换回圆点；点左 / 右半条也能翻）取代右边的滚动提示条。
    目录、字体、划线列表仍是上下滑 + `PageScrollbar`
  - 12-28 **置顶 = 书签带**（取代封面左上角的图钉角标：白圈盖住封面、和实体书架不搭）：暗红燕尾带从书脚垂过搁板边沿，画在行间留白里，不挡封面。
    颜色 `RibbonRed`（InkTheme）
  - 12-29 **一套 = 后面多露两卷书壳边**（取代封面右上角的册数圆角标，下面几条提到角标的都作废）：第一卷的书口后面露出 `EdgeGray` 实灰、1px 深边的书壳，
    逐卷右错 4dp、矮 4dp（`volumesBehind`；只有两卷的套露一卷）。截图上比过全用白页边（只像一本更厚的书）和白书壳（线条发虚），都分不出是一套。
    册数只在点进去后的顶栏右端淡写「N 册」（`SeriesBar`）；读屏仍念「共 N 本」
  - 12-30 **上色**（用户要在彩墨上再打磨；三乘三、封面大小、留白都没动）：
    - 搁板 = 浅木色台面 + 深一档板沿（3 → 6dp）+ 1px 深边，取代只勾线的灰板（像线框图）；书脚一道深线、右边台面上一块平涂影子（光从左上来）。全部平涂，不用渐变 / 模糊。
      木色按系统的 γ1.42 反推，压完落在面板 16 级灰阶上（`WoodTop` / `WoodFront` / `WoodEdge` / `WoodShade`）
    - 一套后面几卷的书壳用**封面右缘那一条的平均色**（`shellColorOf`，压暗到 0.85、亮度封顶 165），取代一律实灰（像阴影）。
      按 1/4 解缩略图来量；从 Coil 的硬件位图回读会让冷启动慢 ≈ 60ms，改掉后和之前持平
    - 书签带加宽到 8dp，搭过板沿处压一道折痕；当前屏的圆点用同一个书签红、大 1/4，其余仍是空心灰圈
  - 主书架平时不显示搜索框：**下滑一次露出搜索框（右端是设置），露出后再下滑 = 刷新书架**，框里写「正在刷新书架…」；上滑 / 翻屏 / 返回键收起。在哪一屏、从搜索框上起手都行。
    没有书 / 没选书库时搜索框一直在，下滑直接刷新。12-26 做过「每次回到书架自动扫一遍」，12-28 用户撤掉
  - 12-28 缩略图文件名带版本和修改时间（`b_v8_<id>_<mtime>.jpg` / `s_v8_…`）：Coil 按路径判等，路径不变当前屏就不换图。旧图留到扫描收尾才删，
    清理按库里实际的 `coverPath`（没变的老书还叫 `b_<id>.jpg`）；重做全部缩略图时不分批落库，最后和 Series 一个事务写。
    扫描落库一律走 `saveScanned`（保留库里当前的阅读状态），不要直接 `upsertBooks`：会把扫描期间读的进度盖回旧值
  - 最后一行下面至少留 28dp 放圆点（`MinBottomGap`），套内和键盘弹出时行间因此略小
- SAF 只给 fd，`java.util.zip.ZipFile` 用不了 → 自写 `scan/ZipReader`（FileChannel 读中央目录，随机读条目）。M3 的 ImagePager 复用它
- 书架翻屏：SPEC 写「点屏幕最下方 1/6 的左/右半」，但那块区域和第三行封面重叠，会抢掉开书的点击 → 上下滑 + **右边距里的滚动提示条**
  （`PageScrollbar`，用户 2026-11-03 取代底部「1 / 3」页脚：1px #999 细轨 + 2dp 圆头黑滑块（12-09 从 3dp 减重），长 = 轨长 / 屏数，上下和网格对齐；点滑块上方上一屏、下方下一屏）。
  目录页（`TocScreen.PagedList`）也用它（11-03）
- 网格固定 **4 列 × 3 行**（12 本/屏，用户 2026-09-17 指定，覆盖 SPEC 的 3 列）；封面尺寸取宽、高两个约束的较小值，矮窗口（键盘弹出）自动减行
- 书架顶栏**常驻**（用户 2026-11-03，取代 09-17 的「平时收起、第一屏下拉才出现」）：顶层是**搜索框**（仿微信读书的胶囊：左 🔍、右设置齿轮，不写提示语、不画竖线；
  只描 #999 细边不铺灰底——彩膜上浅灰底就是白；12-09 起在 56dp 顶栏里偏下 13dp/3dp，居中时像挂在状态栏上）；点框进搜索，同一个胶囊里 🔍 换成返回箭头（退出搜索）、齿轮换成清空 ✕（有字时）。
  进入一套时是「← 套名」，和搜索框同高（56dp）。
  顶层书架在第一屏再下拉 = **刷新书架**（`ShelfViewModel.rescan`，同设置里的「重新扫描」，增量 ≈ 1.3s）；套内 / 搜索里下拉不触发。
  已经有书时扫描**不换掉书架**，只在搜索框里写一句「正在刷新书架…」（不写进度数字，免得顶栏反复局刷）；书库为空时才是整屏「正在扫描 x/y」。
  全 app 不画分割线，靠留白分组
- **顶层书架按最近阅读排序，封面下是进度条而不是书名**（用户 2026-10-25 定，取代 10-24 的「首屏第一行 = 最近阅读 4 本 + 两个分区标题」；SPEC 原列为一期不做）：
  - 顺序（`arrangeByRecent`）：读过的在前、按 `lastOpenedAt` 倒序（每翻一页都会更新）；一套按套内最近读的那一卷算；没读过的在后，保持书名自然排序。
    **新加入的排在前面、但在置顶之后**（用户 2026-12-24）：排序时间 = max(最近阅读, `Book.addedAt`)，所以之后读了别的书，新书往后让。
    `addedAt`（DB v7，`MIGRATION_6_7` 加列）= 第一次扫到的时间，同一次扫描的都一样（彼此按书名）；老书是 null，顺序照旧；原地替换文件不算新加入；
    一套按最晚加入的那一卷算（来了新卷整套靠前）；从搜索里「加回书架」也算刚加入
    **只在顶层**（含刚点开搜索、还没输字时）；套内按卷序（漫画顺着卷读），搜索结果按书名
  - 说明文字：顶层 = 封面下沿 5dp 处一道和封面同宽的进度线：已读 2dp 圆头黑线、未读一串 2dp `EdgeGray` 圆点（间距 6dp，从右端排起；
    11-03 用户不要整条灰底轨的「方框」感；12-09 方头虚线改圆点，12 道虚线像尺子），读过一点黑段至少 3%，**不写百分数**
    （用户 2026-11-03：书架更整洁，进书就看得到）；没读过 = 什么都不画但占位。
    **12-10 用户要求顶层也写回书名**：进度线下 6dp 一行灰色书名（同套内 / 搜索的样式，中间省略），没读过的书名照样对齐；
    说明变高，行间留白相应变小（仍是 3 行）
  - 一套的进度（`shelfProgress`）= (最近读的那一卷的卷序 + 那一卷的进度) / 卷数：91 卷读到第 13 卷一半 ≈ 14%；回头重读第 1 卷会掉回去，是「读到哪」不是「读了多少」
  - 每本的进度是 `Book.progress`（0–1；DB v2 用 `ALTER TABLE` 加列——Book 里有阅读进度，不能靠重建 + 重扫）：文字 = `PageEstimator` 的估算页码比例，会小幅跳动；
    漫画 = 页序 / 总页；原版 = Readium `totalProgression`，没有就按「第几章 + 章内进度」粗估。DAO 里 `COALESCE(:progress, progress)`：传 null 不覆盖旧值
  - 数据：冷启动首帧用 `Library.reads`（书库快照里算好）；之后以 `ReaderApp.reads`（常驻订阅、只取 id / seriesId / lastOpenedAt / progress 四列，书库加载完才开始）为准。
    **不能**只跟 `library` 走：`library` 阅读时停掉，回书架首帧是旧值，顺序会先旧后新、多刷一次屏。录屏核对过（读单本返回、读套内一卷经套内返回）：
    首帧就是新顺序，之后只有系统状态栏 / 时钟的变化。`ReaderApp` 在顺序变了时把新首屏 12 张封面预取进内存；每存一次进度都会走到，首屏没变就跳过
- **长按封面菜单**（用户 2026-12-05，SPEC 原列「多选管理」不做）：`ShelfItemMenu`，点外面 / 返回关。
  12-29 用户把底部抽屉改成**贴着那本书的小窗**：横排一行字，尖角指着封面，放书下方（正好落在行间）、最后一行放上方；菜单里不写书名，确认删除时才写。
  上 / 下按确认那一步的高度定，点「删除」不换边；确认里「取消」在右，正盖在刚点过的「删除」上，防连点误删。书架内容变 / 翻屏 / 键盘起落就收起（位置会对不上）。录屏核对过每步 1 帧
  顶层 = 置顶 / 移出书架 / 删除；套内 = 移出（这一卷）/ 删除；搜索 = 加入或移出 / 删除。
  置顶、移出记在 DB v5 的 `ShelfMark` 表（key = `ShelfItem.key`，不放进 Series：它每次扫描整表重建）；置顶的排最前、后置顶的在前，书脚垂一条暗红书签带（`ribbon`，只在顶层画，见上面 12-28）。
  移出 = 文件不动、只是不上书架，搜索里仍搜得到、长按可加回（加回时连所在的套一起放回）。
  删除 = `DocumentsContract.deleteDocument` 真删文件（一套 = 整个文件夹），小窗里先换成一句确认；删掉后直接清记录，不等重扫；划线保留
- 说明文字用灰 `#5A5A5A`（封面是主角，纯黑会抢眼；16 级灰下仍清楚）；角标 20 → 26dp（20dp 像个污点）→ 12-09 收到 23dp、内边距 6dp（第一行一排置顶时白圈太密），字 12sp
- 成套条目的册数是封面**右上角的圆形角标**（白底黑边，20dp，三位数拉成胶囊；用户 2026-09-20 指定，原来是书名下「共 N 本」一行）
- 纵向留白（用户 2026-09-20 反馈「整体靠上、底部留白多」）：封面宽度顶满、高度有余，余量**均分到网格上方、行间、下方 rows+1 段**
  （11-03 起本机 ≈39dp）；搜索框下面本来那 8dp 算进上方那段，「框底 → 封面顶」和行间、最后一行 → 屏底看上去一样宽。
  封面尺寸由宽度定，纵向余量只能进留白：竖向间距天然比列间距（24dp）大
- 全屏共用 24dp 边距（`ScreenMargin`）：封面外缘、顶栏图标字形边缘、设置页文字都对齐到这条线
- 封面列间距 = `ScreenMargin`（24dp，用户 2026-09-17 对照微信读书后要求加大；原来是 ≈17dp，边距比间距大、显得挤）；封面到书名 8dp。封面因此略小（219 → 211px 宽），省下的高度自动均摊到行间
- 封面 **4dp 小圆角**（用户 2026-12-09，呼应设备屏幕窗口的圆角；≈7.5px，再大像 App 图标不像书）：`CoverShape`，图片 clip、#999 描边和占位封面同一个 shape
- 封面**统一 2:3**（用户 2026-09-17 对照微信读书后要求）：`ContentScale.Crop` 居中裁切铺满槽位，描边画在槽位上。之前是按原比例贴左贴底，
  比例不一的封面让列间距看起来参差。代价：特别瘦长的封面（如海賊王彩色版 ≈ 1:1.78）上下会裁掉一截
- **封面缩略图按 Kaleido 「印」出来**（2026-10-28）：`LibraryScanner.writeThumbnail` 裁 2:3、缩到书架格子的实际像素
  （`shelfCoverSizePx`，本机 212×318，显示时 1:1 不再重采样）、**保留彩色**（试过灰度，用户明确要彩色）、饱和度 1.25、
  固定 γ0.85 提亮中间调补回彩膜吃掉的亮度。试过按图自动色阶：白字不到 0.5% 像素的深色封面被整张拉亮 1.5 倍、变成另一张图，撤了。
  版本号 `THUMB_VERSION`，`covers/.vN` 标记；版本变了 `ReaderApp` 启动时主动全库重扫一次（≈10s）。
  试过按下封面反相当点按反馈（Kindle 式），录屏看到阅读器的白页在点击后 60ms 就盖上来，反相看不见只多一帧，撤了
- **对照微信读书墨水屏版打磨**（用户 2026-10-29「不如微信读书精致」）：真机截图并排比对，差在两处——它的封面是浅灰 1px 细边、我们是黑框，
  把封面「框死」；我们的进度条没有底轨，1% 就是封面下一个黑点，像污渍。改为描边和进度底轨都用 `EdgeGray` #999999
  （16 级灰第 9 级；之前试过 #CCCCCC 底轨几乎是白所以去掉了）。微信读书封面下写粗黑书名，我们按用户 10-25 的决定仍是进度条（11-03 起不带百分数）
- 无封面的占位封面用衬线字（设备有 Noto Serif CJK）
- 扫描跳过所有点开头的文件 / 目录（用户书库里有 macOS 的 `._xxx.epub` 伴生文件，会被当成坏书并排到每套第一本）；一套的封面取排序后第一本**有封面**的书
- 书名说明用中间省略（`TextOverflow.MiddleEllipsis`）：同一套的书名区别在末尾「卷01」
- 说明文字行高用 sp 计算进网格高度，系统字号放大时封面让位、文字不裁切
- 搜索框不画光标（闪烁动画关不掉）；`LocalIndication` 用空实现（新版 Compose 不接受 null）
- 书库 / 设置在 `ReaderApp.onCreate` 就开始加载，`ShelfViewModel.ui` 有同步初值，首帧直接是书架
- 测试书库：`python3 tools/gen_test_library.py` 生成 `reader-test/`（304 本合成 EPUB），`adb push reader-test /sdcard/Books/`；设备上已有一份
