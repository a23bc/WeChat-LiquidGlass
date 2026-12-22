# 微信 / QQ 底栏液态玻璃 · WeChat-LiquidGlass

为微信和 QQ 打造的 iOS 26 风格液态玻璃底部导航栏 · LSPosed 模块（libxposed API 102）· 玻璃渲染由 [Glasmio](https://github.com/NEORUAA/Glasmio) 提供（固定 v0.1.7）

## ✨ 特性

- 🫧 **Glasmio 玻璃材质**：底栏玻璃不再手写 AGSL——背景采样、模糊、折射、边缘色散、
  高光、阴影全部走 Glasmio 的导航玻璃材质配方（pinned `0.1.7`，跟随其 iOS 材质还原）
- 💧 **玻璃滴选中动效**：切换标签时液滴滑动、回弹；**支持横向拖拽切换**，跟手拉伸、松手吸附
- 🎯 **原生功能完整保留**：图标、红点、未读数、图标渐变、长按菜单全部仍走应用自己的实现——
  原生底栏保持在玻璃层之上并且可交互
- 🔍 **背景实时跟随**：玻璃折射的是当前页面的真实内容，切页即变
- 🧩 **双宿主**：微信与 QQ 共用一套安装器，差异集中在 `HostApp` 一张表里
- 🌗 **深浅色跟随**：读取应用 uiMode，辅以标签色众数探测交叉校验
- 📱 **系统要求**：Android 12+（API 31，Glasmio 的最低要求）。API 31/32 使用 Glasmio 的
  标准模糊材质，API 33+ 才有完整 AGSL 折射

## 📦 安装

1. 准备支持 **libxposed API 102** 的 LSPosed 环境，设备系统 **Android 12+**
2. 安装 APK，在 LSPosed 中启用（作用域已限定 `com.tencent.mm` 和 `com.tencent.mobileqq`，
   只勾选想改造的那个也可以）
3. **强制停止**微信 / QQ 后重新打开

> 日志 tag：`LiquidGlass`

## 🔍 工作原理

两个应用的主界面结构几乎是双胞胎——内容区铺满全屏，底栏以 `layout_gravity=bottom`
浮在它上面，同处一个 FrameLayout——所以安装器只有一套：

```
Hook Instrumentation.callActivityOnResume
  └─ 主界面 Activity：按类名定位底栏（两家资源 ID 都被 AndResGuard 混淆，不可用）
       └─ 布局手术：把底栏搬进 LiquidGlassHostLayout
            ├─ 玻璃层 ComposeView（Glasmio 导航玻璃，backdrop = 底栏原本的全屏兄弟）
            ├─ 应用原生底栏（背景已清空，仍可交互：图标/红点/长按原样保留）
            └─ 液滴层 ComposeView（跟随选中项，可拖拽，重放一份 1.1× 的标签行副本）
```

两层 Compose 由 [`GlasmioOverlay`](src/main/java/io/github/liuran001/mmliquidglass/GlasmioOverlay.kt)
喂料：Glasmio 的 `rememberCanvasBackdrop` 用 `ViewGroup.drawChild` 显示列表重放，把真实
的原生视图（页面、标签行）画进玻璃的采样源——玻璃折射的就是屏幕上真实的像素。Kotlin 钩子层
（Installer / TabBarBridge / HostApp）只负责定位、搬家、主题探测与弹簧物理；全部视觉
（材质、折射、高光、阴影、液滴透镜）都交给 Glasmio。

应用相关的部分全在 [`HostApp`](src/main/java/io/github/liuran001/mmliquidglass/HostApp.kt) 里：

| | 微信 | QQ |
|---|---|---|
| 包名 | `com.tencent.mm` | `com.tencent.mobileqq` |
| 主界面 Activity | `ui.LauncherUI` | `activity.SplashActivity` |
| 底栏 | `ui.LauncherUIBottomTabView` | `widget.QQTabWidget`（默认）<br>`widget.QQTabLayout`（灰度） |
| 切页信号 | `setTo(int)` | `setCurrentTab(int)` |
| backdrop | `CustomViewPager` | `tabcontent` / `ViewPager2` |
| 额外处理 | — | 隐藏自带的 `QQBlurViewWrapper` |

QQ 同一个安装包里带了新旧两套底栏，服务端开关 `tab_layout_9065_116522266`
默认关闭，即绝大多数用户跑的是 `QQTabWidget`（`android.widget.TabWidget` 子类）。
两套都在表里，运行时按实际存在的那个走。

## 🛠️ 构建

需要 **JDK 21**、**Android SDK 37.1**（含 build-tools 37.0.0）。在 `local.properties`
里指向你的 SDK：

```properties
sdk.dir=/path/to/android-sdk
```

```bash
./gradlew moduleApk        # 等价于 assembleRelease + 注入 + 对齐 + 重签名
```

产物：仓库根目录的 `LiquidGlass-vX.Y.Z.apk`（debug 签名）。Gradle 任务链在 AGP 打包后
自动完成 `META-INF/xposed` 注入 → zipalign → 用同一把 debug key 重签名。

构建走 R8 压缩：Glasmio 依赖里约 74MB 的 SFCompose 符号资产被整体排除，用不到的图标
代码被 R8 剥掉，液滴菜单的 JNI 库也不进包——模块 APK 保持在几 MB 量级。

### 可调参数

| 参数 | 位置 | 默认 |
|---|---|---|
| 底部抬升 | `GlassConfig.barOffsetDp` | 12dp |
| 每列额外留白 | `hugContentWidth()` | 32dp |
| 按压 puff | host View `navigationPressScale` | 规范 14.55dp expansion |
| flex 形变 | `loupeFlex` 加速度驱动 + 软钳制 | 规范（IosLoupeMotion.kt:352-388） |
| 液滴透镜抬升 | `GlasmioOverlay.kt`（+16dp 加性，usesRefraction 门控） | 随按压淡入 |
| 玻璃材质配方 | Glasmio `0.1.7`（固定 tag） | 库默认 |

### 液滴

静止时是不透明磨砂体（无折射回退设备才是 10% 黑/白纯色块）；按住/拖拽时按 `pressProgress` 淡入 Glasmio 透镜：

```
refractionHeight = 10dp × p, refractionAmount = 14dp × p
```

液滴的 lens 采样 **页面 + 其上记录的底栏表面层**（`rememberCombinedBackdrop`，规范
GlassBottomBar.kt:438-441）；静止是不透明磨砂体（`liftedContent=null`——原生图标
压在 lens 之上，lift 副本会把字形双绘）。flex 拉伸因子作用在 lens 层上，原生标签行
保持原尺寸。

### 动画

运动弹簧与形变全部用 Glasmio 的实现（库内 `LiquidMenuSpring` 闭式阻尼振子 +
`NavigationTabMotion` / `IosLoupeMotion` 参数）：

| 弹簧 | 阻尼比 / 响应（规范出处） | 驱动 |
|---|---|---|
| center | .85/.20 追踪 · .85/.40 静止 | 液滴中心 px（NavigationTabMotion.kt:338-340） |
| width | .85/.30 追踪 · .85/.60 静止 | 标签宽度（:341-343） |
| lift | 1/.25 | lens 抬升 = 按压进度（:344）；释放需 ≥.22s 悬挂且到位（:266-272） |
| puff | .625/.262→.314 按压 · .375→.6/.4→.36 释放 | 底栏缩放（GlassBottomBar.kt:698-715） |
| flex×3 | .56→.90/1 阻尼 × .444→.50 | loupeFlex 加速度形变 + 前缘漂移（IosLoupeMotion.kt:352-388、NavigationTabMotion.kt:282-316） |

flex 拉伸由加速度驱动（匀速不形变），越界走 UIKit 软钳制 tanh 肩部
（`loupeSoftClamp`，IosLoupeMotion.kt:310-321）；单一底栏 puff 由 host View 携带
（`navigationPressScale`，14.55dp expansion），玻璃、lens 与原生图标同比例同步缩放。
`release()` 会**等液滴接近目标**才释放按压进度（NavigationTabMotion.kt:266-272），
这样甩动读起来是一个连贯动作而非"滑动 + 单独退按压"。

点击切换也走同一条路径（press → 移动 → release），与拖拽完全一致。

## 🙏 致谢

- [NEORUAA/Glasmio](https://github.com/NEORUAA/Glasmio) — Apache-2.0，导航玻璃材质与交互渲染（固定 v0.1.7）
- [sjtt2/HeyBox-LiquidGlass](https://github.com/sjtt2/HeyBox-LiquidGlass) — MIT，本项目的灵感来源
- [libxposed/api](https://github.com/libxposed/api) — Apache-2.0

## 📄 License

本仓库贡献与组合作品以 [GPL-3.0-only](LICENSE) 发布。衍生自
liuran001/WeChat-LiquidGlass（上游 MIT，Copyright (c) 2026 liuran001，
声明保留于 [LICENSES/MIT-liuran001.txt](LICENSES/MIT-liuran001.txt)；改动声明见 [NOTICE](NOTICE)）。
依赖：Glasmio（Apache-2.0，构件自带通知）、libxposed/api（Apache-2.0）、
androidx（Apache-2.0）；汇总见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
