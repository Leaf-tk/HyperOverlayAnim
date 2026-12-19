# HyperOverlayAnim

为小米 HyperOS **负一屏（智能助理）** 与 **全局搜索** 补齐原生级 App 打开 / 关闭过渡动画（含关闭回弹缩放与触摸打断）的 Xposed 模块。

## 功能特性

- **负一屏（`com.miui.personalassistant`）**：支持小部件卡片打开 App 时的圆角放大过渡、关闭 App 缩回原卡片位置、毛玻璃/透明底卡片快照保留，以及关闭动画期间点击任意位置的即时触摸打断。
- **全局搜索（`com.android.quicksearchbox`）**：支持首页常用应用、最佳匹配及带图标的应用列表项从图标平滑放大打开与缩回关闭；自动过滤纯文字搜索建议与高亮边框，避免误接管或全屏截取。
- **原生系统链路（ElementSurfaceTransition）**：基于 HyperOS 原生 `android.app.ElementSurfaceTransition` 与 `ISurfaceInfoUpdateCallback` 注入 `ActivityOptions`，命中桌面原生 element 过渡过滤器，无需修改系统 APK。
- **libxposed API 102 热重载**：支持 `autoHotReload=true`，递增 `versionCode` 覆盖安装即可在 `system_server` / SystemUI / 宿主进程内热更新 Hook。

## 实现原理

1. **宿主侧（负一屏 / 全局搜索）**
   - 监听 `View.dispatchTouchEvent`，捕获被点击的卡片或 App 图标的屏幕矩形、圆角半径与 View 引用。
   - 在 `ContextImpl` / `Instrumentation` / `IActivityTaskManager` 启动出口将 `ElementSurfaceTransition`（包含预绘制快照子 `SurfaceControl` 与回程 `ISurfaceInfoUpdateCallback`）注入 `ActivityOptions`。
   - 关闭动画触发时，通过回调回写目标矩形与圆角，并在动画期间支持 `ACTION_DOWN` 即时打断。
2. **系统侧（`system_server` & `com.android.systemui`）**
   - 放行负一屏与搜索进程携带的 `ElementSurfaceTransition`，绕过 `occludesParent` 限制并缓存转场信息以支持路由跳转与关闭回程挂载。
   - 通过自定义 Binder IPC 桥接宿主进程与 WM Shell，实现关闭动画期间的触摸穿透与即时打断。

## 安装与使用

### 环境要求

- Xiaomi HyperOS（已在 Android 17 / SDK 37 环境验证，依赖 HyperOS 原生 `ElementSurfaceTransition` 接口）
- 支持 **libxposed API 102** 的框架（如新版 LSPosed）

### 作用域配置

安装模块并在 Xposed 管理器中启用以下作用域：

- 系统框架（`system` / `android`）
- 系统界面（`com.android.systemui`）
- 智能助理（`com.miui.personalassistant`）
- 搜索（`com.android.quicksearchbox`）

首次启用或新增作用域后，建议重启对应宿主进程（负一屏 / 搜索）及系统框架。

## 本地构建

使用 JDK 17 与 Android SDK（`compileSdk 36`）构建 Release APK：

```bash
./gradlew assembleRelease
```

输出路径：`app/build/outputs/apk/release/app-release.apk`

## 许可证

本项目采用 [The Unlicense](LICENSE) 协议发布至公有领域，你可以自由复制、修改、商用、闭源或以任何方式分发，无需署名。
