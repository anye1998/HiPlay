# 项目检查（2026-11-29 20:2x，0.2.30 / 49）

范围：`shared`（协议与设备，25,977 行 Kotlin）、`common`（界面与外壳，3,817 行）、`mobile`（打包壳）、
`hicar-auth`（原生 HiChain）、`automotive`（遗留模块）。检查方式：全量单测、lint、逐类引用扫描、
资源与清单核对、文档与实车日志对照。

## 一、结论摘要

- **能发版的部分是健康的**：`shared` + `common` 单测 321 项全绿（297 + 24），`:mobile:lintDebug` 只有
  1 条 unused-resource，`0.2.30` 可构建可签名。
- ~~有一个模块已经坏了~~ **已处理**：`:automotive` 连资源都链不上（缺 `string/app_name`、`xml/locales_config`），
  而它一行源码都没有，CI 也从不构建它 —— 是删 CarPlay 时留下的空壳，已连同模块声明、Car App 依赖一起删除。
- **界面的最大问题不是样式，是文案与结构**：224 处中文直接写死在 Kotlin 里，`strings.xml` 只有 2 条；
  `HiCarHostActivity` 2,326 行把两个页面、设置分区、诊断、会话编排混在一个文件里。做界面之前先解决这两条，
  否则每改一次界面都会多出一处"说法和实现对不上"——本次就已经抓到一处：设置页仍写「这条链路还没有在实车上
  跑过」，而有线在 11-29 19:52 已跑通（已改）。
- **功能上没有发现新的硬故障**：无线整条、多指、麦克风上行、扫码、回连仍未实车，这是已知边界，不是本次新问题。

## 二、构建与测试

| 项 | 结果 |
| --- | --- |
| `:shared:testDebugUnitTest` | 297 项通过（39 个测试类） |
| `:common:testDebugUnitTest` | 17 项通过（审计、导出、FileProvider 路径、日志报告） |
| `:hicar-auth:testDebugUnitTest` | 0 项（只有原生 HiChain，靠实车握手验证） |
| `:mobile:lintDebug` | 通过，**0 条**（清理后；清理前唯一一条是 `config_advanced_audio_channel_mapping`） |
| `:mobile:assembleDebug` + zipalign/apksigner | 通过，`0.2.30 (49)`，SHA-1 `fc212363…58c` 未变 |
| `:automotive:*` | 已删除（2026-11-29）；删除前构建失败于 `string/app_name` / `xml/locales_config` |

`automotive` 的现状：`automotive/src/main` 只有 `AndroidManifest.xml`、`res/values/config.xml`、
`keepRules/rules.keep`，没有一行 Kotlin/Java；`versionCode 1201` 还是 CarPlay 时代的号。它引用的
`@string/app_name`、`@xml/locales_config`、`@mipmap/ic_launcher`、`@style/Theme.Xcertplay` 原本在
CarPlay 的资源里，随 `007c518` 一起删掉了。

## 三、功能矩阵（代码 → 验证）

验证状态只有三档：**实车**（有日志或明确记录）、**单测**（有测试但没上车）、**未验证**（只有编译）。

| 功能 | 主要代码 | 验证 |
| --- | --- | --- |
| 有线整链（CDC-NCM + TUN + ARP + car-info） | `HiCarWiredLink`、`HiCarNcm*`、`HiCarWiredVpn`、`HiCarCableControl` | **实车**（11-29 19:52：NCM 布局、拨号、视频 1920×944、触摸、音频都在这条线上） |
| 画面接收与显示模式 | `HiCarVideoSink`、`HiCarHiSight*`、`HiCarDisplay*`、`HiCarVideoFit` | **实车**（画面与触摸）；三种显示模式逐一实车确认过 |
| 音频分路 / 声道 / 车速增益 | `HiCarAudioSink`、`HiCarAudioRouter`、`HiCarSpeedGain` | **实车**（19:52：media 自动、navigation 声道 14 同时出声） |
| 单点触摸 | `HiCarUiInput`、`HiCarHostActivity.videoTouch` | **实车**（日志 `touch: down 1 point(s)`） |
| 多指触摸 | 同上（快照包） | 单测（1/2/10 指）；**未实车** |
| 方向盘 / 媒体键 | `HiCarMediaKeyForwarder`、`HiCarMediaKeySession` | 单测；**未实车**（手机是否选回按键未知） |
| 无线整条（P2P 5 GHz 开点 → 协商 → DMSDP） | `HiCarController.prepareNetwork`、`WifiP2pGroupManager`、`HiCarNetworkNegotiator` | 单测；**未实车**（手机拨不过来，见 `HICAR_RECON`） |
| 扫码配对 | `HiCarPairingCode`、`HiCarQrCode` | 单测 + 模拟器渲染；**未实车** |
| 主动回连 / 插线自启 | `HiCarReconnect`、`HiCarAutoReconnect`、`HiCarUsbAttachReceiver` | 单测；**未实车** |
| USB 授权无障碍 | `HiCarUsbAccessibilityService` | 单测；**未实车** |
| 麦克风上行 | `HiCarMicrophone` | 编译 + 服务声明（日志里已 announce）；**未实车** |
| 视频档位 / 帧率 | `HiCarVideoSettings`、`HiCarHiSightWire` | 单测；画质差异**未实车** |
| 扫描暂停（无线防卡顿） | `HiCarController.holdNetworkSearch`、`WifiScanPause` | 单测（本日新增）；**未实车** |
| 开机自启 / 成文输入 | — | 明确不做 |

## 四、代码问题清单

### P0 必修

1. ~~**`:automotive` 模块不可构建**~~ **已完成（2026-11-29）**：删除模块目录、`include(":automotive")`、
   `libs.androidx.app`（CarPlay 的 Car App 库，无任何源码引用）与版本目录里的三个 car-app 条目。
   顺带发现：`androidx.annotation` 一直是从这个库里传递来的，删除后改为显式声明
   （`libs.androidx.annotation`，1.9.1）。APK 从 26.48 MB 降到 26.03 MB，`car/app` 条目 0 个。
2. **界面文案与事实不符**：`HiCarHostActivity:838` 原文「这条链路还没有在实车上跑过」。**已改为**
   「2026-11-29 已在车上跑通（画面、触摸、声音都走这条线）」。这类问题的根因是文案散落在代码里（见 P1-5）。

### P1 做界面之前应处理

3. ~~**三个零引用类**~~ **已完成（2026-11-29）**：删除 `hud/BydVehicleCapabilityProbe.kt`、
   `BluetoothDiagnosticSnapshot.kt`。`network/WirelessStartupPolicy.kt` 里的 `WirelessStartupFailure` /
   `WirelessStartupException` 其实被 `P2pStartupRecovery` 用着（引用扫描只看类名，看不见文件内的类型），
   所以只删了没人用的 `object WirelessStartupPolicy`（六个常量全为 0 引用）。
4. **两个巨型文件**：`HiCarController` 2,322 行（协议 + 网络 + 会话 + 策略）、`HiCarHostActivity` 2,326 行
   （连接页 + 会话页 + 设置分区 + 诊断 + 会话编排）。界面重做时 Activity 必须拆，否则每加一个控件都在
   2,000 行文件里改。
5. ~~**文案全部硬编码**~~ **已完成（2026-11-29）**：两个界面的中文全部进
   `common/res/values/strings.xml`（199 条，默认语言即简体中文）；三个选项枚举去掉 `title`/`detail`，
   文案集中到 `ui/HiCarOptionText.kt`——顺带修掉一处中文漏进英文日志（`window mode … (全屏显示)`）；
   `HiCarSpeedStatus` 不再拼句子，测试改为断言数字。UI 代码里只剩 1 条含中文的字面量，是那句引用按钮名的英文日志。
6. ~~**尺寸没有 token**~~ **已完成（2026-11-29）**：`ui/UiSpace.kt` 九个具名间距 + `UiSize.qr`，
   两个界面的 `.dp` 字面量全部替换（值未变，只改名，视觉留给下一步）。
7. **界面零测试**：`common` 的 17 个测试全是审计/导出/路径/日志，没有任何 Compose 渲染或交互测试。

### P2 记录在案

8. **通知链路在新系统上会被拦**：清单只有 `USE_FULL_SCREEN_INTENT`，没有 `POST_NOTIFICATIONS`，
   而 `targetSdk = 37`。Android 13+ 上「插线自动启动」的通知（`HiCarUsbAttachReceiver`）发不出来，
   全屏意图也受限制。本车 API 29 不受影响，但这是一条迟早要补的路径。
9. **`hicar-auth` 无单测**：原生 HiChain 只有实车握手与 `HiChainStepTest` 覆盖的封装层。
10. **文档状态滞后**：`docs/HICAR_WIRED.md` 的"仍未验证"四条已被 11-29 实车日志否定（已在该文件加
    「现行结论」注记）；`docs/OPENHC_COMPARISON.md` 表里"有线：整条未实车"同样过期。
11. **历史偏好键**：`P2pConfigurationMemory` 用 `carplay_wifi_p2p_success`，改名会丢已学到的信道，暂不动。
12. **lint 唯一一条**：`config_advanced_audio_channel_mapping` 未使用，可直接删。

## 五、界面现状（下一步的起点）

技术栈：Jetpack Compose + Material3，深色 `darkColorScheme`，全部用代码搭，无 layout XML。
`decorFitsSystemWindows` 关闭，内边距由 `HiCarWindowMode` 自己算（隐藏栏不留缝、显示栏不压画面）。

| 页面 | 代码 | 内容 |
| --- | --- | --- |
| 连接页 `SetupScreen` | `HiCarHostActivity:535` | 标题、状态、6 位连接码（`displayMedium` 等宽）、二维码、开始/停止、最近事件 |
| 会话页 `SessionScreen` | `:670` | 全屏 `TextureView` 画面 + 悬浮控制（返回/主页/设置），触摸转发 |
| 设置页（叠加层） | `HiCarSettingsScreen` | 显示 / 画面质量 / 声音 / 按键 / 连接 / 诊断 / 关于 七个分区 |
| 诊断 | `HiCarHostActivity:926` + `HiCarDeviceAudit` | 加密自检、设备体检、root 探针、导出/分享日志、嗅探 0xFDEE |

必须保留的约束（写代码前先记住）：

- **不能用新 Activity 打开设置**：会 pause 本页，`TextureView` 的 `SurfaceTexture` 变黑（`docs/HICAR_UI.md`）。
- 界面简体中文；日志英文；机型码/包名/签名都不能动。

## 六、做界面之前的建议顺序

1. **清理**（半天）：删 `:automotive` 与三个零引用类、删那条未使用资源。让"整仓能构建"成立。
2. **文案与 token 资源化**（1 天）：中文进 `strings.xml`（默认 zh，`values-en` 可留空壳）；间距/字号/圆角
   进 `UiTokens`；顺手把「有线未实车」这类过期说法统一到一处。
3. **拆 Activity**（1–2 天）：`HiCarHostActivity` 只留 hosted 状态与视频/触摸绑定；
   `ui/SetupScreen.kt`、`ui/SessionScreen.kt`、`ui/settings/*.kt`、`ui/DiagnosticsSection.kt`；
   Activity 与控制器之间加一个 `HiCarUiState` + `HiCarUiActions`，界面不再直接调 `HiCarController` 的几十个方法。
4. **视觉**：连接页（连接码为主角、状态用色块、主按钮唯一）、会话页（悬浮条 + 手势 + 可隐藏）、
   设置页（分区折叠、诊断默认收起）。
5. **验收**：Compose + Robolectric 渲染测试覆盖三页与关键交互；再用一次上车看真机字号与触控。

## 七、本次已改动

- `HiCarHostActivity:838` 有线链路文案改为「已在车上跑通」。
- `docs/HICAR_WIRED.md` 加「现行结论（2026-11-29 19:52）」，说明上文"未验证"是历史记录。
- 文案资源化与尺寸 token 化（见 P1-5、P1-6）；新增 `HiCarSettingsScreenTest` 渲染设置页两种状态。
- 删除 `:automotive` 模块、三个零引用类（保留被用到的异常类型）、Car App 依赖与未使用资源；
  同步 `README.md`、`docs/HICAR_RECON.md`（模块表原本还写着 AirPlay/iAP2/`samples`）、`docs/BUILD.md`、
  `docs/HOTSPOT_JOIN_VALIDATION.md` 的过时命令。清理后：单测 321 项全绿（界面拆分后）、lint 0 条、APK 可构建。
