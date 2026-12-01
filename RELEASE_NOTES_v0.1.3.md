# MultiPicture Next v0.1.3 — 双击彻底不响应 / 判定放宽

针对反馈「双击切图完全没有反应」，这一版把双击判定链路和“解码中”集合分别加固了一遍。

## 🔧 判定与容错

### 1. 容忍桌面把一次轻点派发两遍
部分桌面（HyperOS/MIUI 上的第三方启动器）会把一次轻点同时经 `onTouchEvent` 和 `onCommand(COMMAND_TAP)` 各送一次，两次间隔只有几毫秒。
旧逻辑会把第二遍当成“新的一拍”覆盖掉上一拍，导致**双击永远凑不齐两拍**，表现就是怎么点都没反应。

现在：
- 间隔小于 `DOUBLE_TAP_MIN_MS`（40ms）的重复事件直接忽略，不再覆盖已记录的那一拍；
- 去重冷却改为只拦截“已完成的双击”，不再穿透到记录阶段；
- 双击窗口放宽为 40~600ms，轻点判定时长放宽到 400ms（更接近系统双击手感）。

### 2. “解码中”集合泄漏会让某张图永远解不出来
`requestDecode` 在解码代际（`decodeGen`，缩放方式切换 / 视口重建时自增）变化后会直接丢弃结果，但**没有把这张图从“解码中”集合里移除**。
之后的每一次解码请求都会被判为“已经在解码”，这张图永远不会就绪；如果它正好是待提交目标，双击就会一直等下去。

现在：代际变化时同步清理集合；并新增**待提交超时看门狗** `PENDING_TIMEOUT_MS = 3s` —— 目标图 3 秒还没就绪就放弃这次待提交，下一次双击重新计算目标，不会永久卡死。

## ✅ 验证
- 模拟器 1080x2220 / Android 15 / 120 张样张：连续 3 组「双击 + 2s」抓图 3 帧互不相同，切图链路正常；
- 双击冷却 `SWITCH_COOLDOWN_MS = 420ms`、预取队列修复（v0.1.2）保持不变。

## 📦 安装
- `versionCode 4`，`versionName 0.1.3`，同签名可覆盖升级。
- 装好后请在「关于 → 版本」确认显示 `0.1.3`。

---

## 上游致谢
- [lllllT/MultiPictureLiveWallpaper](https://github.com/lllllT/MultiPictureLiveWallpaper)
- [tamanegi](http://www.tamanegi.org/prog/android-apps/)（public domain）
