# HiCar 接收端 1.0

把一台没有前装 HiCar 的安卓车机变成 HiCar 会话里的「车」这一侧。1.0 是第一个在真车上把整条路走完的版本：
插上数据线，手机弹窗、输入六位码、出画面、出声音、方向盘/触摸可用、语音助手能用这块屏的麦克风说话。

- 包名 `com.anye1998.hiplay` · Android 7.0+（API 24）· GPL-3.0-only
- 安装包：`hiplay-1.0-debug.apk`（本机 debug 密钥签名，可直接装）
- 支持的连接方式：**USB 数据线**（无线链路尚未打通，见下）

## 已经在这台车上验证过的（有日志）

车机：比亚迪 宋 Plus，Android 10（SDK 29），QUALCOMM trinket，12.8" 1920×1080。手机：Mate 80 Pro Max。

| 能力 | 结论 | 证据 |
| --- | --- | --- |
| 有线链路 | 端到端通：USB 车机信息 → 手机枚举成 CDC-NCM → 用户态网卡 + VPN 隧道 → 控制/画面/声音 | 2026-12-04、2026-12-05 两次实车会话 |
| 画面 | 7200 帧 0 丢；12-05 那次 `offering 1920×942`、解码输出 1920×944、`window follows the picture`，两侧无黑边 | 两次会话日志 |
| 声音下行 | AAC 48 kHz 立体声，两条 lane 分别落在音乐与导航声道；4500 包 0 丢 | 2026-11-29、2026-12-04 |
| 麦克风上行 | 9 次语音助手会话全部走完「触发 → 200 + OPTIONS → SETUP → 手机连 TCP」，其中 2 次送满 10 秒人声（峰值 22250 / 16254） | 2026-12-04 |
| 麦克风自检 | 车上自检：峰值 30813/32767、92% 实时、AAC 编码可用 | 2026-12-04 |
| 触摸 | 点按、滑动位置准确；返回/主页可用 | `docs/HICAR_MIGRATION.md` §7.49 |
| 六位码配对 | 六位码被接受，配对后免码回连 | 同上 |

## 这一版新增的

- **音乐与导航各自的输出音量**（设置 › 声音 › 输出音量，0–100%，默认 100%＝原样）。
  车机音量旋钮到 1 档仍偏响时，用它往下压；连接中拖动立即生效，不用重连。它只改本机写进
  `AudioTrack` 的采样，不动车机和手机的音量；随速增益在这个比例之上再加。
- 画面尺寸按可见内容区协商（状态栏 / 导航栏保留时不再出黑边），并在手机真正来问的时候才解析。

## 还没有验证 / 已知限制

- **无线链路没打通**：BLE 广播用的是可解析私有地址（RPA），手机没有 BR/EDR 地址可拨，所以不弹框。
  改这个要动 ROM（`own_addr_type = PUBLIC`），见 `docs/HICAR_MIGRATION.md` §7.10。请用数据线。
- **方向盘按键、多指触控**：协议与实现都在，只有单测覆盖，还没有上车按过。
- **输出音量的听感**：35% 之类的刻度在模拟器上验证了数值与持久化，真实功放上的响度只能上车听。
  手机若把导航播报混在音乐流里，此时「导航音量」不起作用（这台手机是分两路的，正常各自生效）。
- **通话**：走蓝牙 HFP，不经过本应用。
- **HUD 与仪表盘输出**：未实现（CarPlay 时期的代码已删除）。

## 安装

1. 把 `hiplay-1.0-debug.apk` 拷到车机安装（文件管理器或 `adb install`）。
2. 打开应用，给齐权限：蓝牙、Wi-Fi、**定位**（Android 10–12L 上开热点和扫蓝牙都由定位门控）。
3. 插数据线。设置里「插线自动启动」默认打开，插上就会拉起接收端并走有线。
4. 手机弹 HiCar 提示 → 输入屏幕上的六位码（或扫二维码）。
5. 连接后按需在设置里调：显示方式、清晰度/帧率、声道、输出音量、随速音量。

## 关于签名

HiChain 的配对密钥用应用 UID 加密存放，而 UID 跟签名绑定。**换签名重新安装，车机上的旧配对就作废**，
手机下一次认证会失败并要求重新输码。这个 1.0 包是用构建机的 `~/.android/debug.keystore`
（SHA-1 `fc212363…58c`）签的；自行重编时请用同一个密钥。

## 许可与来源

GPL-3.0-only。基于 [xcertplay](https://github.com/shilapi/xcertplay)，移植
[huducat586/hicar-android-receiver](https://github.com/huducat586/hicar-android-receiver)（MIT）与
[GGBondLab/OpenHC](https://github.com/GGBondLab/OpenHC)（GPL-3.0-only）的做法；HiChain 来自
OpenHarmony `deviceauth_lite` / `huks_lite`（Apache-2.0）。详见 `docs/THIRD_PARTY_NOTICES.md`。

## 下载哪一个

发行页上的 `hiplay-1.0-debug.apk` 就是车上验证过的那个包（`versionCode 68`，`versionName 1.0-debug`），
用构建机的 debug 密钥签名（SHA-1 `fc212363…58c`），可以直接覆盖安装在 0.2.x 的 debug 包上，配对不会失效。

- SHA-256：`53fb86bf64783db39e4fce64e764ce5085e7d3a06d3e02247ce04e00b96a5b46`
- 仓库自带的 release 工作流（`android-release.yml`）会用**另一把 release keystore** 打正式包；
  两把密钥不同，签名一旦变化，Android 只允许先卸载再装，而卸载会清掉 `app_hicar-huks` 里的配对密钥
  （手机要重新输码）。所以替换安装请用上面那个 debug 包，除非你愿意重配一次。
- `version.json`（站点的「有新版本」清单）这次没有跟着改：它只登记 release keystore 签名的包，
  不该把 debug 包推给更新检查。（发 1.0 之后，那套清单连同下载站点在 2026-12-08 一并删除——
  应用内本来就没有更新检查模块，发布只剩 GitHub Release 里的 APK 与 `SHA256SUMS.txt`。）

## 这一版对应的提交

标签 `v1.0` 指向 `2648fa9`（`main` 上的 release: 1.0，加上合并远端 `version.json` 的那次 merge）。
