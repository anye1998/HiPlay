# HiPlay 1.1.2

本轮没有协议改动，全部是稳定性、兼容性、体积与仓库治理。每条都注明依据，方便回查。

## 审核后补做的部分

这一版来自一次外部审核，合并前逐条核过代码与说法。审核自己的文字有六处与它带的代码不一致，已改：
README/BUILD 声称 release 开了 R8（实际是故意关的）、BUILD 把 CMake 记在 `:shared`（应是 `:hicar-auth`）、
`scripts/hicar-live.sh` 仍在拉 `Download/DiPlay`（导出目录已改名，取日志会一无所获）、
当时仓库里的 `docs/LOCALIZATION.zh-TW.md`（后已删除）描述了不存在的 `values-zh-rTW/` 与被删掉的资产、
`docs/HICAR_MIGRATION.md` 说自定义 action 仍可用（实测在 API 29 上被签名权限拒绝）、
清单注释暗示第三方门已关（`HiCarUsbAttachAlias` 仍可被任意 UID 显式启动）。

另外补了两处：`HiCarController.redial` 在 BLE 扫描回调线程被读，加了 `@Volatile`（漏掉的表现恰好是
"听到广播却不拨"）；版本号跳了却没有 CHANGELOG 段，已补。

## 发布用的包

发行资产是 **debug 签名**的 `hiplay-1.1.2-debug.apk`（versionCode 77，18 735 398 字节，
签名 SHA-1 `fc212363…58c`），可以覆盖 1.0.x / 1.1.x 安装，HiChain 配对不会掉。
`android-release.yml` 用 release keystore 打的那个包签名不同，装不进已有 debug 安装，因此不作为发行资产。


## 崩溃与卡顿

- 音频 lane 表（`HiCarAudioSink` 的 `lanes`）原先是不加锁的 `LinkedHashMap`，`reset()` / `close()`
  在无锁状态下遍历，而音频接收线程可能同时通过 `offer()` 新增 lane。这会在停止或失去焦点时抛
  `ConcurrentModificationException`，而且抛在主线程的停止路径上。现在映射的读写统一在一把锁内，
  遍历取快照。
- `offer()` 与 `close()` 的竞态一并处理：`closed` 之后不会再新建 lane，晚到的帧被原地清零。
- 停止路径不再长时间阻塞主线程：音频 lane 与视频解码线程改为先 `interrupt()` 再 `join(80 ms)`
  （原来是每条 lane 300 ms，最多五条，合计可达 1.5 s）。慢车机上这是 ANR 风险。
- 音频解码输出不再每块分配 `ByteArray`：每条 lane 复用一个按需增长的缓冲。

## API 兼容（minSdk 24）

- `HiCarVideoSink` 的 `SurfaceTexture(false)` 是 API 26 才有的构造函数，此前在 Android 7.x 上会在
  第一帧抛 `NoSuchMethodError`。现在低于 8.0 时不宣告显示服务、改用窗口自己的纹理，并在日志里
  说明；README 的环境要求同步注明“画面投影需要 Android 8.0”。
- `HiCarController` 只在 API 26+ 才把 LocalOnlyHotspot 列为热点后端（该类本身是 `@RequiresApi(26)`）。
- `HiCarDeviceAudit` 的 `Process.waitFor(超时, 单位)` 是 API 26：7.x 回退到无参 `waitFor()`。

## 权限与安全

- `HiCarUsbProbe` 注册自定义广播时补上 `RECEIVER_NOT_EXPORTED`（Android 13+ 不加会抛异常，而异常被
  `runCatching` 吞掉，表现是 USB 授权结果永远不回来）。
- 移除全局 `android:usesCleartextTraffic="true"`。本项目全部是原生 TCP/UDP socket，该开关对它们
  从未生效，只把整个应用的安全姿态降到底。改为 `network_security_config.xml`：默认拒绝明文，仅
  放行 `127.0.0.1` / `localhost`。
- `HiCarHostActivity` 改为 `exported="false"`。启动它的入口（两个 launcher alias、USB attach alias、
  设置门厅 Activity、USB 接收器）都在同一应用内，同 UID 启动不受 `exported` 限制。原先对外暴露的
  自定义 action `…action.HICAR_HOST` 单独做成 alias，并加签名级权限 `${applicationId}.HICAR_HOST`。
- USB 插线 alias 与接收器保持对外可见：系统必须以它投递 `USB_DEVICE_ATTACHED`，这是功能约束；
  它只能把界面拉起来，拿不到任何数据。

## 构建与体积

- 移除从未被引用的依赖：`media3-exoplayer` / `media3-exoplayer-hls` / `media3-ui`、`work-runtime`、
  `jmdns`（`common`）、`bouncycastle` / `jmdns`（`shared`）。APK 里曾能直接看到 BouncyCastle 的
  `pqc/*.bin.properties`。
- release 仍然**不做** R8 压缩（AGP 9 里 `optimization` 默认就是关闭，原来那行 `enable = false`
  等于重复声明，已删）。开启压缩需要证明“只有名字能到达”的代码不被裁掉：`app_process` 入口、
  HiChain 的 JNI、`SystemProperties` 反射、用枚举 `name` 拼出来的日志文案都在这个范围里，而没有
  instrumentation 测试能覆盖混淆后的包在车机上的行为。本轮做的是**删除死依赖**（体积收益的真来源），
  压缩留作独立任务。
- `shared/ambient-consumer-rules.pro` 补上 `WifiScanPauseMain`、`Byd13CatalogProbeMain` 的
  `main` keep 规则：这两个类是 `app_process` 按名字启动的，`main` 在 Kotlin 侧没有任何引用，
  一旦哪天真开压缩就会被裁掉。
- 删除无用资源：`common/src/main/assets/settings-backup.html`、`settings-code.html`、
  `shared/src/main/assets/navigation_test.pcm`（全仓库零引用）。
- 清掉 CarPlay 时期的构建残留：`DIPLAY_AUTH_ASSETS_DIR`、`assembleStandaloneDebug`、
  `verifyStandaloneAuthentication`，以及 mobile 清单里对 `Theme.Xcertplay` 的引用。
- 仓库路径含空格时，`settings.gradle.kts` 直接给出原因（ndk-build 不接受 `APP_BUILD_SCRIPT` 带空格），
  不再让 NDK 报一句 “points to an unknown file”。
- `rootProject.name` 由 `xcertplay` 改为 `HiPlay`；主题 `Theme.Xcertplay` → `Theme.HiPlay`。

## lint 门禁

- CI 现在对 `:shared`、`:common`、`:mobile` 三个模块都跑 lint。此前只跑 `:mobile`，而它只有清单，
  永远输出 “No issues found”；真正有代码的两个模块分别有 25 与 20 个 error 级问题。
- 这些 error 中的真实缺陷已按上文修复；其余是 lint 看不到运行时权限检查的误报，按文件/函数加了
  `@Suppress("MissingPermission")` 并写明检查在哪。`dispatchKeyEvent` 的 `RestrictedApi` 同样加了
  注释性抑制。
- 不再有任何工作流发布 APK：`publish` 作业已整个删除，tag 也不再触发构建。runner 上签出来的包
  与车机已信任的密钥不同（debug 密钥每个作业现生成，release 密钥又是另一把），装进已有安装必须先卸载，
  而卸载会删掉 `files/hicar-huks`，配对得重新做。发行改为本地打包后手动 `gh release create`
  （见 `docs/BUILD.md` 的 “Publishing a release”）。

## 品牌与文档

- 诊断报告目录 `Downloads/DiPlay` → `Downloads/HiPlay`（含 FileProvider 路径与界面文案），并修正
  “Android 11+ 可直接用 File 写公共 Downloads”的错误说明：API 30+ 的 scoped storage 会拒绝，
  该兜底只在 ≤ API 28 有效。
- `AGENTS.md` 重写为当前仓库的模块、命令与不变量（原来是 DiPlay 时期的 `:home`/`:maphost` 与类名，
  照它执行会直接失败）。README 的“修复还在分支上”“`samples/*` 演示应用”“release 需要
  `DIPLAY_AUTH_ASSETS_DIR`”等过期描述同步修正。
- issue 模板指向本仓库（`anye1998/HiPlay`），去掉 CarPlay/iPhone 措辞。
- 删除与 `android.yml` 内容重复的 `build-android-tv.yml`。

## 配对可靠性

- HiChain 引擎（`libhicarauth.so` / `libnetiface.so`）不在仓库里，由
  `scripts/fetch-hichain-sources.py` 拉取。没有它构建照样成功，但任何配对都不可能完成，界面上
  只有一句 “the native engine is not in this build”。普通 CI（`android.yml`）现在也执行同一个
  拉取 + 校验步骤并缓存产物，debug 包不再是无引擎的。
- 密钥库（`app_hicar-huks/hks_keystore`）损坏时（换签名、写入被打断、跨版本残留），`hks_init`
  返回 `-1015 HKS_ERROR_INVALID_KEY_FILE`。会话路径本来就会用 `hks_refresh_key_info()` 自愈，
  但“加密自检”只报告第一次的失败，看起来像引擎坏了。自检现在做同样的恢复并明说结论：根密钥已
  重建、旧身份已失效、手机需要重新配对一次。真机验证：手工写入乱码后自检输出
  `PASS hks_init: recovered an invalid key file … pair the phone once more`，随后所有检查全绿；
  同样的损坏状态下按「开始」，接收端正常起来（`--- receiver started … ---`、广告已开）。
- `HiSight` 的视频解码器改为三档回退（`low latency` → 去掉 `low latency` → 裸 `mediaFormat`）。
  海思 `OMX.hisi.video.decoder.avc` 在配置阶段拒绝 `low-latency` 键并抛 `CodecException`，原代码
  因此放弃解码、不宣告显示服务，表现是“连得上但黑屏”。真机上现在输出
  `H.264 decoder ready (800×480, no low latency)` 并宣告显示服务。

## 验证记录

- 单元测试 451 个用例（`:shared` 408、`:common` 43，共 59 套件），0 失败 0 错误。
- 三个模块 lint 均为 0 error（`:shared` 26 warning、`:common` 31、`:mobile` 0）。
- Android 12（API 32）与 Android 10（API 29）模拟器上各做一遍：`install -r` 覆盖安装成功
  （versionCode 71 → 77，`firstInstallTime` 保留，说明确实是覆盖而非卸载重装）、冷启动 0.5–1.4 s、
  设置六个分页无崩溃、无线启停循环三轮无 `ConcurrentModificationException`。
- Android 10 上诊断导出落在 `/sdcard/Download/HiPlay/hicar-log-<时间戳>.txt`，走的是 MediaStore 分支，
  验证了“API 30+ 不能直接 File 写公共 Downloads”的判断与兜底顺序。
- 体积（debug、含四 ABI 引擎）：17.9 MB；release 未压缩 11.4 MB；临时开启 `optimization`
  压缩到 3.9 MB，但未经实车验证，因此不采用（见上）。
- 真机（HUAWEI MatePad Pro，Android 12 / SDK 31，`arm64-v8a`，当作“假车机”）：
  `install -r` 覆盖安装成功（versionCode 77，`firstInstallTime` 保留），加密自检 15 项全 PASS，
  解码器回退到 `no low latency` 后宣告显示服务，无线接收端可启动、广播 11 字节 0xFDEE service data，
  蓝牙地址正确读出（`94:E9:EE:54:10:64`）。
- 已覆盖的启动路径：显示服务协商（`display: offering 1920×1080`）、有线监听、一次性 VPN 授权
  （`VPN allowed; the cable can be driven now`）。
- 本地复现步骤写在 [BUILD.md](BUILD.md) 的“Verify on a local Android 10 emulator”一节。

## 仍未处理（需要实车或更大改动）

- 会话仍由 Activity 持有，没有前台 Service。正在传输时进程被回收，链路会一起消失。这项改动会碰
  界面与生命周期，必须在实车上回归，未在本轮动手。
- 有线 NCM 每个方向仍是单条在飞的同步 `bulkTransfer`；改成 `UsbRequest.queue` 多缓冲能降抖动，但
  没有实车无法验证，未改。
- 没有 instrumentation 测试。模拟器能验证到握手之前（模拟器没有蓝牙适配器与 USB 主控），配对、
  HiChain、DMSDP、音视频解码与按键通道仍需一次实车会话。
- 包名仍是 `com.anye1998.hiplay` / 代码包 `com.shilapi.xcertplay` 两套；改名会改变组件名与配对
  状态，不在本轮范围。
- `docs/BUILD.zh-TW.md`、`docs/COMPATIBILITY.md`、`docs/LOCALIZATION.zh-TW.md` 等历史文档仍留有
  CarPlay 时期的段落，本轮只重写了 `AGENTS.md`、`README.md`、`docs/BUILD.md` 与本文件。
  （这些旧文档已在 2026-12-25 的 docs 清理中删除，见 CHANGELOG 1.1.4。）
