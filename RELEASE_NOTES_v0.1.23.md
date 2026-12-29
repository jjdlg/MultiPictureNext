# MultiPicture Next v0.1.23 — 跟随系统 Monet 主题 + 液态玻璃内容透出

## 更新

- **主题跟随系统 Monet**：`ThemeController` 改用 `ColorSchemeMode.MonetSystem` + `ThemeColorSpec.Spec2025`，
  取色跟随系统壁纸主色（Android 12+；系统不支持时退回默认浅/深色）；
  状态栏/导航栏图标深浅改为跟随应用当前主题，而不是只跟系统深浅设置走。
- **液态玻璃真正透出内容**：设置页把顶部避让改成列表首个留白项，内容滚到顶栏下方时
  `GlassTopAppBar` 的 backdrop 现在能采样到滚动内容，磨砂/渐进模糊可见；切 Tab 时顶栏折叠状态同步复位。
- **状态卡回到 Miuix 卡片语言**：概览页状态卡改用原生 `Card`（16dp 圆角、12dp 统一边距），
  启用时用 `primaryContainer` 轻着主题色；诊断信息改为两行脚注，去掉自绘大圆角浅底与 300dp 竖向柔光。
- 应用逻辑、壁纸轮播与权限行为均无变化。

## 兼容

- `minSdk 33`（Android 13+），同一签名可覆盖升级；无数据格式变化，APK ≈ 2.4 MB。
