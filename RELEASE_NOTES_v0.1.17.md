# MultiPicture Next v0.1.17 — 玻璃顶栏与工程瘦身

## 亮点

- **玻璃顶栏**：顶栏改用 `miuix-blur` 的 `layerBackdrop` + `progressiveTextureBlur`，
  随滚动折叠呈现磨砂玻璃质感；底层另铺 90% surface 兜底，任何设备都不会透出内容影响可读。
- **体积从 7.8 MB 降到 2.3 MB**：开启 R8 代码压缩与资源裁剪（`isMinifyEnabled` / `isShrinkResources`），
  同步清理不再使用的降级路径。

## 兼容性变化

- `minSdk` 由 26 提升到 **33（Android 13）**：`miuix-blur` 要求 API 33，属于换取玻璃质感的代价。
  Android 8～12 的设备将无法安装本版本，可继续使用 v0.1.16。
- 权限表述同步收敛：图片读取用 `READ_MEDIA_IMAGES`，按原路径读取文件夹仍可选授予「所有文件访问」，
  不授予时自动退回 SAF 目录选择。

## 其它

- README 同步更新（界面小节、版本表、权限表、安装要求）。
- 设置页、壁纸渲染、分区索引、定时切图等行为不变，仅界面与工程配置调整。

## 安装

下载 `app-release.apk` 直接覆盖安装即可（与 v0.1.x 同一签名）。
