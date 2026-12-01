# MultiPicture Next v0.1.7 — 40 万张图库的内存与「卡回第一张」修复

这一版针对「图库很大（实测 42 万张）时偶发卡死，恢复后回到刚设壁纸时那张」做了四项工程化处理。

## 🔍 为什么和 42 万张直接相关

- 索引表常驻内存：每张图原先持有一个 `ImageRef`（含 `File` 对象、路径字符串、`name`、`key`）≈ 350~500 字节，
  42 万张就是 **150~210 MB** 常驻内存；
- 解码缓存另外占 `maxMemory / 4`；
- 两者叠加后，系统在内存紧张时会直接回收壁纸进程（LMK）。进程一重启，`currentIndex` 从 0 开始 →
  显示的就是「刚设置壁纸时出现的第一张」；
- 另外，原先每 10 分钟对 42 万个目录项做一次全量重扫 + 全量排序，扫描线程与解码线程抢 CPU，
  双击/定时切图会明显变慢，观感就是「卡死」。

## 🛠 本次修复

### 1. 单张索引对象瘦身（省 60~80 MB）
- `ImageRef` 不再为每张图持有 `File` 对象（`File` 内部会再存一份等长的路径字符串），改为只存路径字符串，
  打开时按需构造 `File`。

### 2. 记住「上次显示的那张」
- 新增 `last_shown_key` / `last_shown_index`（写入 SharedPreferences，异步 `apply()`，不阻塞绘制）；
- 进程被回收后重新扫描的第一件事就是按 key 找回原位（找不到再退回记录的序号），
  **不再回到第一张**。

### 3. 重扫间隔按图库规模放大
- `> 20 万张`：60 分钟一次；`> 5 万张`：30 分钟一次；否则仍是 10 分钟；
- 仍只在「壁纸可见且当前没有扫描进行中」时触发。

### 4. 内存压力下主动让出缓存
- 图库 `> 20 万张` 时解码缓存预算从 `maxMemory/4` 收缩到 `maxMemory/8`；
- 注册 `ComponentCallbacks2`：`TRIM_MEMORY_RUNNING_LOW` 及以上主动 `cache.evictAll()` 并清空失败退避表，
  把「被系统直接杀掉」换成「牺牲一点解码命中率」。

## ✅ 验证
- 模拟器 1080×2220：安装新包后双击切图正常、切图后写入 `last_shown_key/index` 正确；
- `am kill` 杀掉壁纸进程后系统自动重新绑定，画面继续输出，无黑屏；
- 真机（42 万张）请观察：卡死频率是否明显下降、是否还会回到第一张。

## 📦 安装
- `versionCode 8`，`versionName 0.1.7`，同签名覆盖升级。

---

## 上游致谢
- [lllllT/MultiPictureLiveWallpaper](https://github.com/lllllT/MultiPictureLiveWallpaper)
- [tamanegi](http://www.tamanegi.org/prog/android-apps/)（public domain）
