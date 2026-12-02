## MultiPicture Next v0.1.14 — 修「自动切次数在涨、画面不变」

v0.1.13 之后你反馈：状态卡上的「自动切 N 次」在涨，但壁纸画面纹丝不动。这是真的，而且根因很具体。

### 根因：每屏一图模式下，`pageOverrides` 把基准索引盖住了

「每屏显示不同图片」打开时，每一屏显示哪张图是这样算的：

```kotlin
private fun pageImageIndex(list: List<ImageRef>, baseIndex: Int, page: Int): Int {
    val override = pageOverrides[page]
    if (override != null && override in list.indices) return override   // ← override 优先
    return ((baseIndex + page) % n + n) % n
}
```

而双击切图在每屏一图模式下走的是 `advanceCurrentPage()`，它会往 `pageOverrides[page]` 里写一条记录——正是这条记录让双击有效。

但定时切图当时调的是 `advanceImage()`（不带参数），它只推进 `currentIndex`：

- `pageOverrides[page]` 存在 → 该屏永远显示 override 里那张；
- 基准索引怎么变，`pageImageIndex()` 都直接返回 override；
- 于是计数一直涨、画面一直不变。

### 修法

定时切图改成和双击**完全同一条路径**：

```kotlin
private fun fireAutoSwitch() {
    lastSwitchWall = System.currentTimeMillis()
    autoSwitchFires++
    prefs.edit()
        .putLong(WallpaperPrefs.KEY_LAST_SWITCH_WALL, lastSwitchWall)
        .putInt(WallpaperPrefs.KEY_AUTO_FIRES, autoSwitchFires)
        .apply()
    prefetchNext()
    // 每屏一图模式必须走「只换当前这一屏」的路径：pageOverrides 的优先级高于基准索引，
    // 只推进 currentIndex 的话，被 override 覆盖过的那一屏永远不会变（画面不动但计数在涨）。
    advanceImage(onlyCurrentPage = config.perScreen)
    drawFrame(force = true)
}
```

`advanceImage(onlyCurrentPage = true)` 在 `perScreen` 打开时会转进 `advanceCurrentPage()`，走 override 那条路；`perScreen` 关闭时行为不变（仍然是推进基准索引）。

### 验证

模拟器上按你的场景复现并修复：

1. 打开「每屏显示不同图片」；
2. 双击一次（此时 `pageOverrides[0]` 已写入，旧版本从这里开始就再也不变了）；
3. 等 40 秒（切换间隔 30 秒）。

裁掉状态栏与 dock，只比较壁纸区域：**平均像素差 38.4**（旧版本同一场景为 0）。计数同时 +1。

### 升级提示

与 0.1.0 起同一签名，可直接覆盖安装。若你设备上「每屏显示不同图片」是关闭的，而这版仍然不变，请把状态卡截图发我——那说明还有第二处遮蔽，我按截图继续查。

### 安装

```bat
adb install -r app-release.apk
```

SHA-256：`08258d4402bafe7a74aec9640fc66466ceb0aa215a5c9856b43bb5d9328af141`（7485301 字节）
