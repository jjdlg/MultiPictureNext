# MultiPicture Next v0.1.5 — 3 秒切图冷却 + 预加载 3 张

按你的建议调整了切图节奏：**双击冷却 3 秒**、**始终预加载后面 3 张**。

## ⚙️ 本次调整

### 1. 切图冷却改成 3 秒
- `SWITCH_COOLDOWN_MS`：`420ms` → **`3000ms`**。
- 触发一次切图后 3 秒内的再次双击会被静默忽略，避免手指连点把解码任务堆起来；3 秒后自动恢复响应。
- 双击判定窗口（40~600ms、轻点时长 ≤400ms）保持不变，只改「两次切图之间的最小间隔」。

### 2. 预加载 3 张（原来是 1 张）
- 发送单张队列 `queuedNextBase/queuedNextKey` 改为 `ArrayDeque<PrefetchItem>`，长度 `PREFETCH_AHEAD = 3`。
- 每次安排切图（含更换图源、重扫完成、双击提交后）都会把队列补满：从「当前基准（有待提交目标时用待提交目标）」往后连算 3 张，逐张触发解码。
- 因为 20 万级图库下大图解码要几百毫秒，提前 3 张意味着连点时的第 2、3 次基本都能命中缓存，直接落图。
- 队列项带 `key`，图库重扫/换源后自动作废；取队列时会跳过「等于当前这张」的项，避免切到同一张空转。
- 预取与 `LruCache`（按 `byteCount` 计，预算为堆上限的 1/4）配合，不会无上限占内存。

### 3. 顺带保留的稳定性修复
- v0.1.2 的预取队列与提交时序修复；
- v0.1.3 的重复派发容忍、`pending` 泄漏修复、3 秒待提交看门狗；
- v0.1.4 的触摸诊断圆环（白=触摸通道，橙=COMMAND_TAP 通道），仍在，用于继续确认事件是否送达。

## ✅ 验证
模拟器 1080x2220 / Android 15 / 120 张样张：以 **3.6 秒间隔**连续双击 3 次，逐帧抓图 3 帧互不相同；3 秒内的重复双击被正确忽略。

## 📦 安装
- `versionCode 6`，`versionName 0.1.5`，同签名覆盖升级。

---

## 上游致谢
- [lllllT/MultiPictureLiveWallpaper](https://github.com/lllllT/MultiPictureLiveWallpaper)
- [tamanegi](http://www.tamanegi.org/prog/android-apps/)（public domain）
