# 新会话交接（Handoff）

> 给接手的 AI / 新会话用：这里只写「不看代码就会踩坑」的东西，产品说明见 README。

## 0. 一句话现状

`MultiPicture Next` v0.1.25（`versionCode 26`），`minSdk 33` / `targetSdk 35` / `compileSdk 37.2`，
Kotlin 2.5.0 + Compose + Miuix 0.9.5-rc06（`miuix-ui` / `miuix-preference` / `miuix-blur` / `miuix-material` / `miuix-glass` / `miuix-icons-symbol`），
AGP 9.5.3，R8 开启（`isMinifyEnabled` / `isShrinkResources` = true，APK ≈ 2.4 MB）。

## 1. 构建 / 安装 / 发版

```bat
set JAVA_HOME=C:\\Users\\86131\\.jdks\\jbr-17.0.14
gradlew.bat assembleRelease --console=plain
:: 产物 app\build\outputs\apk\release\app-release.apk
```

- 签名：`keystore.properties` + `app/release.jks`（均在 `.gitignore` 里，**不要提交**）；缺失时静默产出未签名包。
- 模拟器（AVD `Pixel_3a_API_35_extension_level_13_x86_64`，1080×2220，无头）：
  ```bat
  emulator -avd Pixel_3a_API_35_extension_level_13_x86_64 -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect -port 5554
  adb install -r app\build\outputs\apk\release\app-release.apk
  adb shell appops set com.multipicture.next MANAGE_EXTERNAL_STORAGE allow
  ```
- 设壁纸：`am start -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT com.multipicture.next/com.multipicture.next.wallpaper.MultiPictureWallpaperService`
  → 点 `Set wallpaper`(540,2060) → 弹窗选第二项(540,1241) → `dumpsys wallpaper | grep mWallpaperComponent` 应含本应用。
- 发版：`git push` 后用 `git credential fill` 取 token → `POST /releases`（tag `vX.Y.Z`）→ `POST /releases/{id}/assets?name=app-release.apk` 上传。
  Windows 上别用 `/tmp` 存临时文件（不存在）。

## 2. 代码地图（`app/src/main/java/com/multipicture/next/`）

| 文件 | 职责 / 关键点 |
| --- | --- |
| `wallpaper/MultiPictureWallpaperService.kt`（约 2700 行） | 壁纸 Service + `PictureEngine`：扫描、分区、索引推进、绘制（全景/每屏/过渡）、倒影、模糊、触摸与双击、自动切换节拍器 |
| `wallpaper/BitmapLoader.kt` | 解码 + `ImageBlur`（下采样 320px → `RenderEffect` 硬件模糊，API 33+ 恒可用） |
| `wallpaper/WallpaperGeometry.kt` | `scaleFor` 三种缩放、`visibleViewport`、`pageCount`、`setOrientation` |
| `data/FolderScanner.kt` | 流式扫描（`sink` 回调模式给分区索引用）、`ImageRef`（只存路径字符串，不存 `File`） |
| `data/ShardIndex.kt` | 24 分区索引落盘（`files/shard_index/sN.idx` + `meta.txt`） |
| `data/WallpaperPrefs.kt` | 所有开关的 key / 默认值 / `WallpaperConfig`（唯一构造点是 `load()`） |
| `ui/settings/SettingsScreen.kt`（约 1170 行） | 三 Tab（概览/显示/切换）、`GlassTopAppBar` 玻璃顶栏、`GlassNavigationBar` 悬浮玻璃底栏、状态大卡、各类 preference |
| `util/WallpaperLauncher.kt` | 四级降级链打开系统壁纸选择器 |

## 3. 不能破坏的不变量

1. **索引推进只走两条路**：`advanceImage(onlyCurrentPage=)`（含每屏模式分支）与 `commitSwitch`。
   `perScreen` 下 `pageOverrides` 的优先级高于 `(base + page) % n`，只改 `currentIndex` 不会让画面变——v0.1.14 的 bug。
2. **定时器只有一个**：`armAutoTick()` 的 5 秒节拍器 + 墙上时间 `lastSwitchWall`；不要重新引入 `postAtTime` 一次性定时器或心跳，
   `visibleNow` 判断只在 `tickAutoSwitch()` 里（离屏不换图），不要把它加回整条链路。
3. **`scheduleFrame()` 不能依赖 `visibleNow`**：双击走的是触摸/`onCommand` 通道，加了可见性门槛就会出现「双击能切、定时不切」。
4. **倒影**：`drawMirrorBand` 的边界必须按像素取整（镜面端向外、羽化端向内）再外扩 `MIRROR_EDGE_PAD`，
   否则 `saveLayer` 取整 + 非抗锯齿遮罩会在羽化端留一条横线（v0.1.x 反复踩过）。
5. **`failed` 不是永久黑名单**：失败只记时间戳，`DECODE_RETRY_MS` 后重试；`lastDrawnPic` 不要置空（黑屏来源）。
6. **顶栏/底栏**：顶栏用 `GlassTopAppBar`（`progressiveBlur = true` + `LayerBackdrop`），底栏用 `GlassNavigationBar`；
   底栏在 `Box(fillMaxWidth, contentAlignment = Center)` 里固定 `Modifier.width(240.dp)`（组件自身会 `fillMaxWidth`，不改宽度就会铺满整屏，用户要紧凑胶囊）；
   两者与内容共用 `rememberLayerBackdrop(backgroundColor = surface)`（内容层挂 `Modifier.layerBackdrop(backdrop)`）。
   不要再自己叠半透明遮罩（会让大标题区的卡片文字透出来），也不要把顶栏改回 `TopAppBar`。
7. **`WallpaperConfig` 只有 `load()` 一处构造**——加字段要同步改 `load()`。
8. 服务里没有 ktx 的 `edit { }` 扩展，写偏好用 `prefs.edit().putX(...).apply()`。
9. **引擎新建后的首次可见不做补切**：`everHidden == false` 时 `onBecameVisible()` 只把计时起点对齐到此刻并直接返回。
   系统长时间息屏会回收进程、点亮时重建引擎，每个实例都补切一次就是「点亮后连闪好几张」；
   同时 `base` 取 `maxOf(lastSwitchWall, prefs 持久值)`，避免多实例各自补切。

## 4. 已验证的语义（别再"修"回去）

- **自动切换**：离屏只累计时间不换图；回桌面时 `onBecameVisible()` 判断
  `elapsed >= interval`（开关「回到桌面就换一张」时为 `>= 60s`）就补切一次；两个分支都受 60 秒节流；
  引擎新建后的首次可见只恢复画面、不补切（见不变量 9）。
- **双击**：以 `ACTION_DOWN` 判定（HyperOS 桌面不一定派发 `ACTION_UP`），冷却 `SWITCH_COOLDOWN_MS = 1200ms`。
- **分区索引**：24 区按位置哈希，按时间（30 分钟 / 1 小时 / 3 小时 / 6 小时）轮换，区内洗牌袋不重样；索引损坏自动回退整库模式。
- **重启续位**：`last_shown_key` / `last_shown_index` 落盘，进程被回收后按 key 找回当前图。

## 5. 验证套路

| 要验什么 | 怎么验 |
| --- | --- |
| 自动切图 | `adb shell input keyevent HOME` 后每 30s `screencap`，`md5sum` 应不同 |
| 离屏不换 | 打开系统设置停 75s，回桌面后看概览卡「自动切 N 次」只 +1 |
| 双击 | `adb shell input tap x y` 两次（间隔 <300ms），比对截图 md5 |
| 分区 | `adb root` 后 `ls /data/data/com.multipicture.next/files/shard_index` |
| 内存/颜色 | 截图后按像素比对（裁掉状态栏与 dock 再算平均差），避免误判 |

## 6. 还可以做

- 3D 屏间过渡（cube / bookshelf 等，参考旧项目 GL 实现，Canvas 下需要 Matrix3D 近似）。
- 英文文案 / 多语言；`CONTRIBUTING` 与 issue 模板。

## 7. Miuix 0.9.5 升级备忘

- `miuix-core` 0.9.5-rc06 里的 `MiuixIcons` 只剩 `Symbol` 子类；旧的 `miuix-icons`（extended，最新仅 0.9.5-rc02）
  引用了已不存在的 `MiuixIcons$Regular`，开 R8 会直接报 `Missing class top.yukonga.miuix.kmp.icon.MiuixIcons$Regular`。
  现在改用 `miuix-icons-symbol`（同 `miuix` 版本）：`MiuixIcons.Symbol.HomeScreen` / `.Image` / `.Ok` / `.Replace`，
  用 `top.yukonga.miuix.kmp.symbol.toImageVector()` 转成 `ImageVector`（`HomeButton` 是圆角方块，不是房子，概览页要用 `HomeScreen`）。
- `isRuntimeShaderSupported` 从 `top.yukonga.miuix.kmp.blur` 移到 `top.yukonga.miuix.kmp.material`。
- `rememberLayerBackdrop` 新签名：`rememberLayerBackdrop(backgroundColor = surface)`，旧 lambda 里没有 `drawContent()` 了。
- 玻璃组件在 `top.yukonga.miuix.kmp.glass`：`GlassTopAppBar`、`GlassNavigationBar`、`GlassNavigationItem`、`Modifier.glass(...)`。
- **主题（v0.1.23）**：`AppTheme` 用 `ThemeController(colorSchemeMode = ColorSchemeMode.MonetSystem, colorSpec = ThemeColorSpec.Spec2025)`
  跟随系统 Monet 动态取色（不支持时自动退回浅/深色）；并在 `MiuixTheme` 内的 `SideEffect` 里按
  `MiuixTheme.colorScheme.surface.luminance() < 0.5f` 设置 `WindowCompat.getInsetsController(window, view)`
  的 `isAppearanceLightStatusBars / isAppearanceLightNavigationBars`（只跟系统深浅走会与 Monet 主题不一致）。
- **设置页（v0.1.23）**：`SettingsPage` 的顶部避让做成 LazyColumn 首个 `Spacer`（顶部 inset + 8dp），
  内容滚动时会钻到玻璃顶栏下方，`GlassTopAppBar(progressiveBlur = true)` 的 backdrop 才有内容可采样；
  底部仍走 `contentPadding(bottom = ...)`；切 Tab 时 `LaunchedEffect(tabIndex)` 复位
  `scrollBehavior.state.heightOffset/contentOffset/overscrollOffset`，否则顶栏会停在收起的小标题。
  `StatusBanner` 改用 Miuix 原生 `Card`（`CardDefaults.defaultColors`，启用时 `primaryContainer.copy(alpha = 0.75f)`，
  默认 16dp 圆角、12dp 左右边距），诊断行改为普通脚注文字，不再自绘 22dp 大圆角与 300dp 竖向柔光。
- **界面选项（v0.1.24）**：显示页「界面」分组由 `AppearancePreferences` 实现，状态在 `AppearanceState`（读写 `WallpaperPrefs.KEY_UI_*`）。`pageScale` 经 `CompositionLocalProvider(LocalDensity provides Density(systemDensity.density * pageScale, systemDensity.fontScale))` 缩放整页；`cardAlpha` 经 `LocalCardAlpha` 传给 `SettingsCard` 的 `surfaceContainer.copy(alpha = ...)`（三档 `UI_CARD_ALPHAS = [1f, 0.82f, 0.62f]`）；`glassBars = false` 时 `effectiveBackdrop = null` 且 `progressiveBlur = false`，顶栏/底栏退回纯色；`backgroundUri` 用 `OpenDocument() + takePersistableUriPermission`，`loadAppBackground()` 在 IO 线程用 `ImageDecoder` 缩到宽 1080，绘制在 `layerBackdrop` 内容层最底层，**默认不叠整屏遮罩**（卡片自带底色负责可读性，背景保持原色）；`KEY_UI_BG_SCRIM` 提供无 / 浅 / 中 / 深（0 / 0.2 / 0.4 / 0.6 的主题色蒙层）可选，仅在已选背景图时显示；玻璃栏采样 backdrop 时连背景一起模糊。下拉统一 `GlassDropdownPreference(backdrop = LocalPageBackdrop.current, ...)`；`Scaffold` 默认自带 `MiuixPopupHost`，无需另挂。改带 setter 的属性时注意别写同名 `setXxx` 函数（会与属性 setter JVM 签名冲突，函数应叫 `changeXxx`）。
- 图标（v0.1.22，HyperOS 4 玻璃叠卡风）：`drawable/ic_launcher_background.xml`（品牌蓝渐变 + 柔光/轻光环）、
  `ic_launcher_foreground.xml`（三张玻璃卡片 + 照片/太阳/山 + 斜向高光 + 投影）、`ic_launcher_monochrome.xml`（单色相框镂空，
  `fillType="evenOdd"`）；`mipmap-anydpi-v26/ic_launcher*.xml` 分别指向它们，别再把 monochrome 指回前景。
