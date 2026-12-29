# MultiPictureNext

一个面向大图库的 **Android 多图实时壁纸（Live Wallpaper）**：把一整个文件夹（哪怕 20 万张）当作壁纸素材，
按屏滑动、按时间自动、或双击手动切换图片，并带真高斯模糊留白、上下对称渐变倒影、锁屏独立图源与缩放的完整实现。

<p align="center">
  <img src="docs/screenshots/overview.png" width="32%" alt="概览：壁纸已启用、已索引张数、切换间隔与锁屏状态" />
  <img src="docs/screenshots/display.png" width="32%" alt="显示与缩放：缩放方式、留白背景、方向校正、倒影、桌面滚动" />
  <img src="docs/screenshots/switch.png" width="32%" alt="切换与锁屏：切换间隔、播放顺序、过渡效果、省电暂停" />
</p>

<p align="center">
  <b><a href="https://github.com/jjdlg/MultiPictureNext/releases/latest">👉 下载最新 APK</a></b>
  &nbsp;·&nbsp; 约 7.1 MB &nbsp;·&nbsp; 无广告 &nbsp;·&nbsp; 不联网 &nbsp;·&nbsp; 无需 Root
</p>

<p align="center">
  <sub>Turn an entire photo folder into a live wallpaper — 200k-image streaming index, per-screen pages,
  screen-to-screen transitions, real gaussian blur letterbox and symmetric gradient reflections.</sub>
</p>

> ## 致敬与来源声明
>
> 本项目的**功能设计、交互逻辑与视觉思路，复刻并致敬自原项目**
> **[MultiPicture Live Wallpaper](https://github.com/lllllT/MultiPictureLiveWallpaper)**（作者 **lllllT**）。
>
> 原项目的上游是 tamanegi 的经典 Java 实现
> [MultiPicture Live Wallpaper](http://www.tamanegi.org/prog/android-apps/)（public domain）。
>
> 本项目基于 **Kotlin / Jetpack Compose / Miuix** 从零重写，不是原项目的分支，也不包含原始 Java 源码。
> 如果你喜欢这个点子，请先去给原项目点一个 Star ⭐。

---

## 项目协作分工

本项目由「产品经理 + 程序员」两位 AI 协作完成，分工如下：

| 角色 | 成员 | 职责 |
| --- | --- | --- |
| 产品经理 | **Gemini** | 需求定义与优先级、交互与视觉方向、验收标准、发版说明 |
| 程序员 | **DSH** | 架构设计、Kotlin / Compose / Miuix 实现、渲染与性能优化、构建与签名配置 |

---

## 目录

- [致敬与来源声明](#致敬与来源声明)
- [项目协作分工](#项目协作分工)
- [特性](#特性)
- [技术栈](#技术栈)
- [下载安装（普通用户）](#下载安装普通用户)
- [使用步骤](#使用步骤)
- [常见问题（FAQ）](#常见问题faq)
- [权限说明](#权限说明)
- [本地构建](#本地构建)
- [项目结构](#项目结构)
- [实现要点](#实现要点)
- [已知限制](#已知限制)
- [致谢](#致谢)
- [许可证](#许可证)

## 特性

### 界面

- **HyperOS 风格三段式**：`Scaffold` + 可折叠大标题 + 底部悬浮胶囊导航（概览 / 显示 / 切换），Edge-to-Edge 沉浸，页面内容按分组拆成三张短列表，单页不再无限下拉。
- **官方图标 + Monet 主题色**：导航与状态卡使用 Miuix 官方 `miuix-icons-symbol` 符号图标；主题用 `ThemeController(ColorSchemeMode.MonetSystem, ThemeColorSpec.Spec2025)` 跟随系统 Monet 动态取色（Android 12+ 取壁纸主色，不支持时退回默认浅/深色），状态栏/导航栏图标深浅也跟随应用主题变化。
- **液态玻璃顶栏与悬浮底栏**：顶栏使用 `miuix-glass` 的 `GlassTopAppBar`（`progressiveBlur` + `LayerBackdrop`），底部导航为紧凑悬浮胶囊 `GlassNavigationBar`（玻璃材质 + 选中指示胶囊）；内容滚动时会钻到玻璃栏下方，顶栏/底栏实时透出模糊内容。
- **界面个性化**：显示页新增「界面」分组——页面缩放（小 / 标准 / 大，整页密度缩放）、卡片材质（默认 / 半透明 / 通透三档透明度）、液态玻璃栏开关、应用背景图（系统文件选择器选图，原图直接绘制在内容层内、默认不叠整屏遮罩，玻璃栏采样时连背景一起模糊，可选「背景遮罩」无 / 浅 / 中 / 深（默认无））；下拉菜单全部改为 `GlassDropdownPreference` 玻璃弹窗，带磨砂背景。
- **设置项分组重排**：概览按「文件夹 → 包含子文件夹 → 存储权限 → 重新统计」排列；显示页拆为「画面 / 方向与兼容 / 桌面滚动」三组；切换页拆为「切换节奏 / 手势与返回 / 过渡效果 / 锁屏与省电」四组，切换动画为「无」时自动隐藏过渡时长选项。
- **状态大卡**：采用 Miuix 原生 `Card` 卡片语言（16dp 圆角、统一 12dp 边距），壁纸启用时用 `primaryContainer` 轻着主题色；上方标题 + ✓，下方三枚胶囊显示张数 / 间隔 / 锁屏模式，再用两行脚注实时显示「分区 18/23 · 本区 0/6 · 59 分后轮换」与「上次切图 19 秒前 · 自动切 89 次」。

### 图库与加载

- **20 万级图片流式索引**：`FolderScanner` 边遍历边回调，设置页的统计数字与壁纸列表都随扫描进度增长，不一次性把目录读进内存。
- **分区索引（数十万张量级）**：整库按位置哈希切成 24 个分区并落盘（`shard_index/`），运行时只把一个分区读进内存，内存占用从「整库」降到「单区」，按时间（30 分钟 / 1 小时 / 3 小时 / 6 小时 / 关闭）轮换，分区内用洗牌袋播放保证一轮不重样；索引文件缺失或损坏时自动退回整库模式。概览页状态卡会实时显示「分区 18/23 · 本区 0/6 · 59 分后轮换」。

- **设置页秒开**：概览页的图片数量走缓存（服务端 24 小时一次的空闲重扫 + 「重新统计图片数量」手动刷新），不再每次进页面都全库扫一遍。

- **定时切图是单节拍器**：只有一个 5 秒一拍的定时源，用**墙上时间**判断是否到点（计时起点落盘到 `last_switch_wall`），只要求 `Surface` 可用，不依赖 `onVisibilityChanged`；进程被回收、Doze、系统冻结恢复后都能立刻补切。
- **离屏不换图，回桌面再补**：切到别的应用期间计时照走但不换图，回到桌面时若已过一个间隔就立刻补切一次；开关「回到桌面就换一张」打开后，只要距上次切换超过 1 分钟，每次回桌面都会换——频繁切 App 也有 1 分钟节流。
- **运行态诊断**：概览卡实时显示「上次切图 x 前 · 自动切 N 次」——两个数字都在涨说明定时器正常，只有前者涨说明是双击在切，都不涨说明节拍器没被调度。

- **定时重扫 24 小时一次、且挑空闲时机**：到期时若正在过渡/刚切完图就顺延 30 秒再试，不会和切图抢 IO；间隔与该时刻图库张数无关（张数本身要靠扫描得出）。
- **扫描 / 解码双线程**：`HandlerThread` 分离（后台扫描线程 + 更高优先级解码线程），大目录扫描不会饿死图片解码，主线程全程只负责绘制。
- **位图缓存**：`LruCache` 以 `allocationByteCount` 计费，预算为 `maxMemory / 4`，解码前按 `inJustDecodeBounds` → `inSampleSize` → 精确缩放的顺序降采样，单张上限约 1600 万像素。
- 排序方式：随机 / 按文件名 / 按修改时间；可选递归读取子文件夹（跳过隐藏目录）。

### 绘制与效果

| 能力 | 说明 |
| --- | --- |
| 三种缩放 | 铺满全屏（Center Crop）/ 显示完整（Fit Center）/ 中等裁切，可选按 EXIF 自动旋转 |
| 留白背景 | 黑色 / 白色 / **真高斯模糊** |
| 倒影 | **上下双向对称**、越远越淡的渐变倒影，可调高度比例与浓度 |
| 每屏不同图 | `perScreen`：一屏一张，滑动即换图 |
| 跟随桌面滑动 | 单图模式：图片随桌面视差平移，可关闭 |
| 屏间过渡 | 6 种特效（交叉淡入 / 淡出淡入 / 缩放进出 / 缩放滑动 / 擦除 / 卡片）+ 跟手滑动、随机轮换 |
| 切换动画 | 4 种特效（淡入淡出 / 滑动 / 缩放 / 翻转）+ 随机、无，时长可选 0.3s / 0.6s / 1.2s |
| 壁纸窗口修正 | 修正部分 HyperOS / MIUI 机型把竖图横向拉宽的 Surface 尺寸问题 |

**真高斯模糊**（不是把缩略图放大）：先下采样到长边 320px，Android 12+ 走
`RenderEffect.createBlurEffect` + `HardwareRenderer` 的硬件模糊（`minSdk 33` 起系统始终可用），结果随解码缓存复用；
结果随解码结果缓存复用，`onDraw` 阶段零额外计算。

**倒影**：以图片真实底边 / 顶边为镜面轴做 `postScale(1f, -1f, 0f, axisY)` 镜像，再用 `PorterDuff.Mode.DST_IN`
叠加自上而下的 `LinearGradient` 遮罩；边界按像素取整并对羽化端外扩，避免 `saveLayer` 取整产生的横线。

**倒影随主图同步过渡**：倒影不是画完主图后再补一笔，而是与主图共用同一套变换与透明度——
切换动画进行时 `FADE` / `ZOOM` 按 `1 - t` / `t` 同步淡出淡入，`FLIP` 前半程 `1 - 2t`、后半程 `2t - 1`，
`SLIDE` 则跟随主图一起平移；`perScreen` 下倒影直接复用该屏的位移/缩放/裁剪矩阵，与主图处于同一变换空间。
因此主图尚未就位时倒影不会提前出现，主图淡入时倒影同步浮现，不会滞后“蹦出来”。

### 交互

- **双击切图**：`WallpaperService.onCommand` 的 `COMMAND_TAP` 与 `onTouchEvent` 双通道识别，带时间窗、位移容差与冷却去抖，可在设置中关闭。
- **定时切图**：30 秒 / 1 分钟 / 5 分钟 / 15 分钟 / 1 小时 / 仅手动；由单节拍器驱动，每屏一图模式下只替换当前这一屏（与双击同一条路径，不会被 `pageOverrides` 遮蔽）。
- **省电模式暂停动画**：同时用 `PowerManager.isPowerSaveMode` 主动查询与 `ACTION_POWER_SAVE_MODE_CHANGED` 动态广播，
  开启后过渡动画与滑动插值降级为瞬时定位，退出省电自动恢复（可在设置中关闭该行为）。

### 锁屏

- **锁屏独立图源**：桌面与锁屏可使用不同文件夹。
- **锁屏独立缩放**：锁屏可单独选择缩放方式（默认跟随桌面），绘制时按 Keyguard 状态取用对应的缩放模式。

---

## 技术栈

| 项 | 版本 / 说明 |
| --- | --- |
| 语言 | Kotlin 2.5.0 |
| UI | Jetpack Compose + Miuix 0.9.5-rc06（`top.yukonga.miuix.kmp`，HyperOS 风格 Compose 组件库；Monet 动态取色 + `Spec2025` 色板） |
| 构建 | AGP 9.5.3 / Gradle Wrapper |
| 编译目标 | `compileSdk 37.2`、`targetSdk 35`、`minSdk 33`（Android 13+） |
| JDK | **17** |

> `compileSdk` 需要 37.2 是因为 Miuix 0.9.5-rc06 的 AAR 元数据要求 `minCompileSdk=37`；
> 运行时行为仍由 `targetSdk 35` 决定。

---

## 下载安装（普通用户）

前往 **[GitHub Releases](https://github.com/jjdlg/MultiPictureNext/releases)** 下载最新版本的 `app-release.apk` 直接安装：

| 项 | 值 |
| --- | --- |
| 最新版本 | `v0.1.25`（`versionCode 26`，约 2.4 MB） |
| 包名 | `com.multipicture.next` |
| 安装要求 | Android 13 及以上（`minSdk 33`），无 CPU 架构限制 |
| 签名 | 项目正式证书，V1 / V2 / V3 全签名，可覆盖升级 |

```bash
adb install -r app-release.apk
```

安装后打开应用授予媒体权限，选择图片文件夹，再点「应用壁纸」即可（详见下方[使用步骤](#使用步骤)）。

---

## 使用步骤

1. 首次启动授予存储权限：
   - Android 11+ 推荐「所有文件访问」（可按原路径直接读取任意文件夹，不复制原图）；
   - 或退化为「照片和视频」媒体权限（仅图片）。
2. 在「概览 → 图片来源」中选择图片文件夹，可开启「包含子文件夹」。
3. 在「显示」页调整缩放方式、留白背景、倒影、每屏不同图与跟随滑动。
4. 在「切换」页设置切换间隔、排序、双击切图、切换动画、屏间过渡，以及锁屏独立图源 / 缩放 / 省电策略。
5. 点击「应用壁纸」完成启用。

---

## 常见问题（FAQ）

**装好后壁纸没有变化？**
先在系统「壁纸与个性化 → 动态壁纸」里选中「多图动态壁纸」，或在应用内点「应用壁纸」并在系统弹窗中选择
「主屏幕」或「主屏幕和锁屏」；部分机型需要重新设置一次才会真正绑定。

**点「应用壁纸」打不开选择器？**
应用按「系统 Live Wallpaper 选择器 → 标准动态壁纸 Intent → 壁纸选择器 → 静态壁纸设置」四级降级，
若四级都不可用，请从系统设置进入动态壁纸列表手动选择。

**双击桌面没有切换图片？**
确认「切换」页的「双击切换下一张」已开启，且在桌面**空白处**双击（桌面图标、文件夹区域的事件不会传给壁纸）。
连续双击有约 420ms 冷却，避免解码任务堆积。

**锁屏和桌面显示不同图片？**
在「切换 → 锁屏与省电」中开启「锁屏使用独立图源」，并单独选择锁屏文件夹与锁屏缩放方式；不开启时锁屏与桌面共用同一图源。

**很耗电吗？**
默认开启「省电模式下暂停动画」：系统进入省电模式后自动跳过过渡与滑动插值。解码均按屏幕尺寸降采样，
不使用 RenderScript，也不常驻大图。

**卸载后壁纸还残留？**
先在系统里把壁纸切换为静态壁纸或其它动态壁纸，再卸载应用。

**图片会被上传或复制吗？**
不会。应用不申请网络权限，图片只在本机按需解码绘制。

---

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `READ_MEDIA_IMAGES` | Android 13+ 读取图片媒体 |
| `MANAGE_EXTERNAL_STORAGE` | 可选，按原路径读取用户指定文件夹（不授予时退回 SAF） |

应用不会上传、复制或收集任何图片。

---

## 本地构建

### 1. 准备环境

- **JDK 17**（推荐 Android Studio 自带的 JBR，或任意 JDK 17）
- **Android SDK**，并安装 `Android SDK Platform 37.2` 与对应 Build-Tools
- 在项目根目录创建 `local.properties` 指定 SDK 路径（该文件已被 `.gitignore` 忽略）：

```properties
# Windows 示例
sdk.dir=C\:\\Users\\<你的用户名>\\AppData\\Local\\Android\\Sdk
# macOS / Linux 示例
# sdk.dir=/Users/<你的用户名>/Library/Android/sdk
```

### 2. 编译

Windows（cmd / PowerShell）：

```bat
set JAVA_HOME=C:\path\to\jdk-17
gradlew.bat assembleDebug --console=plain
```

macOS / Linux：

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew assembleDebug --console=plain
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

### 3. 构建正式包（Release）

Windows：

```bat
gradlew.bat clean assembleRelease --console=plain
```

macOS / Linux：

```bash
./gradlew clean assembleRelease --console=plain
```

产物：`app/build/outputs/apk/release/app-release.apk`

签名采用**可选启用**策略，构建脚本会自动探测：

| 条件 | 行为 |
| --- | --- |
| 根目录存在 `keystore.properties`，且其中 `storeFile` 指向的密钥库存在、密码与别名非空 | 自动创建 `release` signingConfig，输出**已签名** APK |
| 上述任一项缺失（典型场景：从 GitHub 克隆后直接构建） | 静默跳过签名，不报错，输出**未签名** APK；`assembleDebug` 完全不受影响 |

需要本地签名时，在项目根目录新建 `keystore.properties`（已被 `.gitignore` 忽略，**切勿提交**）：

```properties
storeFile=release.jks
storePassword=<你的密钥库口令>
keyAlias=<你的别名>
keyPassword=<你的密钥口令>
```

并把密钥库放到 `app/release.jks`（`storeFile` 相对 `app` 模块目录解析）。密钥库可用 `keytool` 生成：

```bash
keytool -genkeypair -v -keystore app/release.jks -storetype PKCS12 \
  -alias multipicture -keyalg RSA -keysize 4096 -validity 10000
```

验签：

```bash
"$ANDROID_HOME/build-tools/<版本>/apksigner" verify --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

> ⚠️ 正式密钥一旦丢失，就无法用同一 `applicationId` 发布可覆盖升级的新版本，请离线备份 `release.jks` 与口令。

### 4. 安装与启用

```bash
# 调试包
adb install -r app/build/outputs/apk/debug/app-debug.apk
# 或正式包
adb install -r app/build/outputs/apk/release/app-release.apk
```

然后在「设置 → 壁纸 → 动态壁纸」中选择 **MultiPicture Next**，或打开应用点击概览卡片上的
「应用壁纸 / 重新应用壁纸」。

---

## 项目结构

```text
MultiPictureNext/
├── app/
│   ├── build.gradle.kts                # 模块构建脚本（含可选 release 签名探测）
│   └── src/main/java/com/multipicture/next/
├── MainActivity.kt                     # 单一 Activity，Edge-to-Edge + Compose 入口
├── data/
│   ├── FolderScanner.kt                # 流式目录扫描（scanStreaming / countStreaming）
│   └── WallpaperPrefs.kt               # 偏好键、枚举（ScaleMode/SortOrder/ScreenTransition…）与配置读取
├── ui/
│   ├── settings/
│   │   ├── SettingsScreen.kt           # Miuix 三段式设置页（概览 / 显示 / 切换）
│   │   └── FolderPickerScreen.kt       # 应用内文件夹选择器
│   └── theme/AppTheme.kt               # Miuix 主题与深色模式
├── util/
│   ├── StorageAccess.kt                # 存储权限探测与跳转
│   └── WallpaperLauncher.kt            # 四级降级：LiveWallpaperPicker → ACTION_CHANGE_LIVE_WALLPAPER → 选择器 → 设置壁纸
└── wallpaper/
    ├── MultiPictureWallpaperService.kt # 壁纸服务：扫描/解码调度、绘制、过渡、倒影、省电、双击
    ├── BitmapLoader.kt                 # 降采样解码 + ImageBlur（真高斯模糊）
    └── WallpaperGeometry.kt            # 缩放系数、可见视口、每屏页数等几何计算
├── build.gradle.kts                    # 根构建脚本
├── settings.gradle.kts                 # 模块声明
├── gradle/                             # Wrapper 与版本目录
├── docs/screenshots/                   # 本文中的三张界面截图
├── LICENSE / NOTICE.md / README.md
└── keystore.properties（本地，不入库）# release 签名配置
```

---

## 实现要点

- **切图入口统一**：定时切图、双击切图、锁屏解锁刷新都走同一个 `advanceImage()`，索引映射为
  `(baseIndex + i) mod n`，重扫（`rescan(resetList = false)`）后按当前图片 key 重映射，不会因为重新索引而“切回固定那一张”。
- **屏间过渡**：以「屏位差 `dx`」为唯一驱动量，逐屏套用与上游一致的公式（跟手位移、交叉淡入、缩放、擦除裁剪、卡片位移），
  随机模式用「进入两屏之间」的上升沿轮换效果；省电暂停或关闭跟随滑动时自动降级为直接定位。
- **绘制零分配**：`Paint` / `Matrix` / `RectF` / 渐变对象全部常驻复用，渐变色仅在几何或浓度变化时重建。
- **倒影同步**：倒影复用主图的 `Paint` / `Matrix` 与过渡进度 `t`（`drawReflection(..., alpha)` → `saveLayer` 的图层 alpha），
  切换动画、屏间过渡、留白模式下的位移与缩放都与主图同帧发生，不额外增加一次解码或一次图层分配。
- **生命周期安全**：`Surface` 重建、可见性变化、配置变更都会重新注册解码视口并恢复定时器；`onDestroy` 注销广播与监听器。

---

## 已知限制

- 上游的 3D 类过渡（cube / rotation_3d / swing / swap / bookshelf）依赖 OpenGL 矩阵，Canvas 无等价实现，本项目暂未提供。
- 界面文案目前仅简体中文。
- 首次索引超大目录（十万级）需要一点时间，期间会先显示“正在索引图片…”，壁纸侧按已扫描到的图片即可开始播放。

---

## 致谢

- [lllllT/MultiPictureLiveWallpaper](https://github.com/lllllT/MultiPictureLiveWallpaper) —— 本项目的功能原型与致敬对象。
- [tamanegi](http://www.tamanegi.org/prog/android-apps/) —— MultiPicture Live Wallpaper 的原始作者（public domain）。
- **Miuix**（`top.yukonga.miuix.kmp`）—— HyperOS 风格的 Compose 组件库，界面的卡片、顶栏、悬浮导航与各类偏好项均来自它。

---

## 许可证

[Unlicense](./LICENSE)（公有领域）。上游原始项目同为 public domain，本项目据此以相同方式发布。

完整的来源说明与署名列在 [NOTICE.md](./NOTICE.md)。

---

<p align="center">
  如果这个项目对你有用，欢迎在 <a href="https://github.com/jjdlg/MultiPictureNext">GitHub</a> 点一个 ⭐ Star，
  或到 <a href="https://github.com/jjdlg/MultiPictureNext/issues">Issues</a> 反馈问题。
</p>
