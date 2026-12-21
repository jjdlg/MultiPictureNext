# MultiPicture Next v0.1.21 — 悬浮底栏恢复紧凑胶囊

## 修复

- **悬浮底栏收窄**：`GlassNavigationBar` 自身会 `fillMaxWidth`，v0.1.20 里铺满了整个屏幕宽度，失去了 Miuix 悬浮底栏的紧凑胶囊感。
  现在外层用 `Box(fillMaxWidth, contentAlignment = Center)` 包住，并给它固定 `Modifier.width(240.dp)`，
  宽度约等于旧版 `3 × 66dp` 项目的自然宽度，居中悬浮。
- 其余界面、设置项与壁纸轮播逻辑不变。

## 验证（模拟器 1080×2220）

| 场景 | 结果 |
| --- | --- |
| 概览 / 显示 / 切换三个 Tab | 底栏均为 240dp 居中胶囊，选中指示与玻璃材质正常 |
| 界面截图 | 已更新 `docs/screenshots/` 三张截图 |

## 兼容

- `minSdk 33`（Android 13+），同一签名可覆盖升级；无数据格式变化，APK ≈ 2.4 MB。
