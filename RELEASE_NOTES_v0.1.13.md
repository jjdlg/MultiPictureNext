## MultiPicture Next v0.1.13 — 定时切图换成「单节拍器」，不再依赖可见回调

这版把自动切换的调度逻辑整个重写了一遍，目标是：**无论系统给不给可见回调、进程被回收几次，到点就切。**

### 为什么之前还是不切

旧逻辑是两套东西并存：

1. `postAtTime(uptime + 间隔)` 的一次性定时器；
2. 15 秒一次的「心跳」兜底。

两套都要求 `visibleNow == true`（引擎自己记录的可见标志）。而双击切图走的是触摸 / `onCommand` 通道，**完全不看这个标志**。

于是 HyperOS 上只要出现「引擎没有收到 `onVisibilityChanged(true)`」的情况（锁屏回来、切过壁纸预览、系统冻结恢复……），结果就是：**双击能切，定时永远不切**——正是你看到的现象。

### 现在的做法

只剩**一个**定时源：5 秒一拍的节拍器。

```kotlin
private fun armAutoTick() {
    mainHandler.removeCallbacksAndMessages(AUTO_TICK_TOKEN)
    if (!engineAlive) return
    mainHandler.postAtTime({
        if (!engineAlive) return@postAtTime
        tickAutoSwitch()
        armAutoTick()          // 自我续命，只有 onDestroy 才停
    }, AUTO_TICK_TOKEN, SystemClock.uptimeMillis() + AUTO_TICK_MS)   // 5 秒
}

private fun tickAutoSwitch() {
    if (config.intervalMs <= 0L) return   // 「仅手动」
    if (!surfaceReady) return             // 只要求表面可用，不看 visibleNow
    val now = System.currentTimeMillis()
    val base = if (lastSwitchWall > 0L) lastSwitchWall else now
    if (now - base < config.intervalMs) return
    fireAutoSwitch()
}
```

要点：

- **计时基准是墙上时间**（`System.currentTimeMillis()`），并且落盘到 `last_switch_wall`。进程被回收、`elapsedRealtime` 归零、Doze 冻结，都不会让计时错乱；
- **不再看 `visibleNow`**，只看 `surfaceReady`；屏幕熄灭 / 表面销毁时跳过这一拍，下一拍照常检查；
- 到点 → `fireAutoSwitch()`：写时间戳 + 计数 → `prefetchNext()` → `advanceImage()` → 强制画一帧；
- `scheduleFrame()` 也不再被 `visibleNow` 卡住，过渡动画在「可见标志丢失」时仍然能出帧。

顺带删掉了旧的 `HEARTBEAT_TOKEN` / `restoreLastSwitchClock()` 等分散逻辑，只留一套代码路径。

### 状态卡多了一个「自动切 N 次」

现在那行是：**「上次切图 10 秒前 · 自动切 3 次」**

- 两个数字都在涨 → 定时器正常；
- 「上次切图」在涨但「自动切 N 次」不动 → 是你在双击，不是定时器；
- 两个都不动、时间一直涨 → 定时器还是没跑（把这张截图发我）。

### 升级提示

与 0.1.0 起同一签名，可直接覆盖安装。

### 安装

```bat
adb install -r app-release.apk
```

SHA-256：`d1176b8f8efc43bc283c01b938c2c29545434362f1247d1a8c16c45387696ead`（7485304 字节）
