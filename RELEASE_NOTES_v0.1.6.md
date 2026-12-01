# MultiPicture Next v0.1.6 — 真机双击不响应的根因修复 + 每屏一图单屏切图

这一版解决「桌面轻点能看到白圈、但双击始终不切图」，并把冷却与预取改成按实际解码成本算。

## 🐞 关键修复：HyperOS 桌面只派发 ACTION_DOWN

- 真机现象：轻点会出现诊断白圈（说明触摸事件**已经**送达动态壁纸），但双击永远不触发。
- 根因：双击判定原先要求**两次 `ACTION_UP`**（抬起）才算一拍。HyperOS 桌面把触摸转给动态壁纸时只保证 `ACTION_DOWN` 到达，`ACTION_UP` / `ACTION_MOVE` 可能根本不派发，于是「永远只有第一拍」。
- 修法：双击改为**两次按下之间的间隔判定**（`DOUBLE_TAP_MIN_MS ~ DOUBLE_TAP_MAX_MS`，40~600 ms，落点间距 ≤ 双击容差）。
  - `ACTION_MOVE` 超过触摸阈值 → 作废这一拍（避免「滑一下 + 点一下」被误判）。
  - `POINTER_DOWN` / `CANCEL` → 作废这一拍。
  - `ACTION_UP` 不再参与判定，只负责清理被拖动的那一拍。
- 副作用收益：iPhone 式的飞速双击、以及部分桌面延迟派发 `UP` 的场景都能正常识别。

## ⚡ 冷却时间按「一张图的解码时长」抵消

- `SWITCH_COOLDOWN_MS`：`3000ms` → **`1200ms`**。
- 依据：20 万级图库下单张大图解码约 0.3~1.0 s（含采样与缩放）；配合「预取 3 张」，1.2 s 已足够让下一张落进缓存，不会堆解码任务，也不会让手感变得像「没反应」。
- 3 秒 → 1.2 秒后，间隔 1.5 s 左右的连续双击都能正常换图。

## 🖼 每屏一图：双击只切「当前这一屏」

- 新增 `pageOverrides: HashMap<Int, Int>`（屏号 → 图片下标）。
- 开启「每屏显示不同图片」时，双击只替换**手指所在这一屏**的图片，其它屏保持原样，不再整屏错位重排。
- 因此一次双击只需要解码 **1 张**图（而不是一整批），预取与冷却都不必为「多屏一起换」买单。
- 目标图未解码时同样走「先保持画面、解码完成再提交」的路径（`pendingPage/pendingPageIndex/pendingPageKey`），不会闪黑。
- 重扫图库、更换图源、修改缩放方式时覆盖表自动清空，与基准索引的映射保持一致。

## ✅ 验证
- 模拟器：连续两组双击（间隔 2 s）逐帧抓图，两帧哈希不同 → 正常换图，无黑帧。
- 真机（HyperOS）：请按「轻点两下」测试；若仍无反应，白/橙圆环的颜色能直接告诉我们事件走的是哪条通道。

## 📦 安装
- `versionCode 7`，`versionName 0.1.6`，同签名覆盖升级。

---

## 上游致谢
- [lllllT/MultiPictureLiveWallpaper](https://github.com/lllllT/MultiPictureLiveWallpaper)
- [tamanegi](http://www.tamanegi.org/prog/android-apps/)（public domain）
