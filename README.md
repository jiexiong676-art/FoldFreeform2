# FoldFreeform — Google Pixel 9 Pro Fold 自由分屏与悬浮小窗助手

专为 **Google Pixel 9 Pro Fold**（内屏 8.0 英寸 / 外屏 6.3 英寸）打造的自由小窗与多开分屏侧边栏，支持：
- **Shizuku 底层 TaskOrganizer / WindowContainerTransaction 直控**：16ms 零闪烁自由拖拽与右下角缩放、免重启激活多窗口、双小窗同时活跃。
- **小窗完整控件**：顶部标题栏（拖拽移动、一键最小化为边缘悬浮气泡、全屏切换、关闭）+ 右下角弧形拉伸缩放把手。
- **折叠屏形态自适应**：自动监听展开（FLAT）、折叠（外屏）与半折叠悬停（HALF_OPENED），切屏后自动重算坐标与边缘气泡位置，绝不越界。

---

## 手机端 2 分钟云端免费生成 APK 安装包（无需电脑）

1. 在手机浏览器打开 [GitHub](https://github.com) 并登录，点击右上角 **`+` -> `New repository`**，创建一个新仓库（名称任意，如 `FoldFreeform`）。
2. 解压本压缩包，在仓库页面点击 **`uploading an existing file`**，将解压后的所有文件（包含隐藏的 `.github` 文件夹）拖入上传并点击 **`Commit changes`**。
   > **提示**：若手机浏览器文件管理器默认隐藏 `.github` 文件夹，也可在上传完普通文件后，在仓库点击 `Add file -> Create new file`，文件名输入 `.github/workflows/build.yml`，粘贴本包内 `build.yml` 的内容并提交。
3. 点击仓库顶部的 **`Actions`** 标签页，等待约 90 秒构建任务变为绿色对勾 ✅。
4. 回到仓库主页，点击右侧/底部的 **`Releases`**，即可直接下载编译好的 **`FoldFreeform-debug.apk`** 并安装到 Pixel 9 Pro Fold。
