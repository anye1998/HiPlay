# HiCar 证据与推断审计（"看不见 ≠ 不存在"）

本文件记录 2026-12-09 那次"无线三次看不见手机"的教训如何抽象成一份可复用的检查清单，以及按这份
清单把全仓过一遍的结果。所有结论都给出文件与行号；没有上车验证的一律标注。

---

## 1. 那次错在三层，不是一层

| 层 | 当时的做法 | 为什么错 |
| --- | --- | --- |
| 观测 | 用 `BluetoothProfile.connectedDevices`（HEADSET / A2DP / GATT）回答"手机在不在车里" | 这个接口只覆盖**正在通话或放歌**的手机。一台只是开着、已配对、空闲的手机在三个 profile 上都是空集；`HiCarConnectedPhones` 的类注释原先把这三者说成"covers the phone is in the car"，那句已在本次审计中改正 |
| 推断 | 集合为空 → "手机不在车里" | 空集只说明"这三个代理看不到"，不说明对象不存在 |
| 表达 | 日志写 `no phone is connected on the hands-free, media or LE profile yet` | 把推断写成了观测。下一个读日志的人（包括写它的人）没有理由怀疑，于是三次尝试都"合理"地什么也没做 |

第三层最贵：错误的措辞会让错误的推断通过事后复查。

---

## 2. 同族的七种失效形态

这一类错误的共同结构是**把"我的观测手段的输出"当成"世界的状态"**。它至少有七种样子：

| # | 形态 | 本仓库的真实例子 | 现在的对策 |
| --- | --- | --- | --- |
| 1 | 空集 ≠ 不存在 | `connectedDevices` 三 profile 全空 → 判定手机不在 | 三个证据源 + `HiCarPhoneRegistry.latest()` 盲拨（`HiCarAutoReconnect.dialKnownNow`） |
| 2 | 单次观测 = 持续事实 | `usedThisPlug` 布尔：一次插入只发一次车信息，失败也不重试 | `HiCarCableInsertion` 按设备名判"新插入"，必要时 `Wait` 后重发 |
| 3 | 代理 ≠ 本体 | 用 A2DP 在线代表"手机在车里"；用 bus 8 代表"手机分流了" | bus 0 也算分流证据（`HiCarAudioRouter.onBus`），`splitting` 单一来源 |
| 4 | 发送 ≠ 送达 | `startAdvertising` 回调成功就认为"广播在空中" | `HiCarBleAdvertiser.requestPublicAddress` 只报"平台接受了这个请求"，可见性交给手机侧扫描 |
| 5 | 超时 = 终态 | profile proxy 1.5 s 不回 → 空集 → 判定不在 | 空集不再直接下结论，改走 `latest()` 盲拨并写明这是盲拨 |
| 6 | 默认值掩盖未知 | `orEmpty()` / `?: false` / `getOrNull()` 把"不知道"折成"没有" | 只在"继续跑"的地方用；下结论的地方要求显式来源 |
| 7 | 异常吞掉 = 成功 | 12-08 的限幅日志 `.format` 参数错，`IllegalFormatConversionException` 打死播放线程，调用方以为还在播 | `HiCarAudioSink.run()` 逐块 try/catch + `recover()` 退避 + `isAlive` 重开 |

第 7 条是同一件事的另一面：**异常也是一种"观测"，吞掉它等于宣称成功**。

---

## 3. 这一课已经写进代码的八处（有证据）

蓝牙与无线这条线上，这一类误判其实已经被系统性地处理过了。这也是为什么 12-09 那个是这一类里
最后剩下的一个：

| 位置 | 做法 | 挡住的误判 |
| --- | --- | --- |
| `HiCarAdvertisementProbe.kt:16-30, 190-229` | 扫描**不加过滤**；结尾按四种情况分别措辞，明写 "heard no BLE advertisement at all … nothing can be concluded" | "没听见" → "没发出" |
| `HiCarBleAdvertiser.kt:239-268` | `NoSuchMethodException` 只报"这个包没法要求地址类型"，明写"要从手机的扫描器读地址再下结论" | "不能设置" → "平台用的是私有地址" |
| `HiCarAccessPointBssid.kt:16-28, 88-163` | 五个来源依次尝试，**每个来源的理由都写进日志**，包括成功时 | "读不到 BSSID" → "没有 BSSID" |
| `HiCarWiredLink.kt:890-936` | `phoneMode` 注释即规则："a description, never a verdict"；`portLayouts` 区分"没换"与"换成 RNDIS" | "没有 NCM 设备" → "手机没有切换" |
| `WifiP2pGroupManager.kt:513-582` | `group == null` 时 `continue` 并累积 `lastReason`，到超时才抛，且把 `lastReason` 带进消息 | 一次 `requestGroupInfo` 的空 → "组没建成" |
| `HiCarWiredVpn.kt:245` | `consented()` = `VpnService.prepare(context) == null`，问系统而不是读自己的标记 | 授权被撤销后仍以为有授权 |
| `HiCarHiSightClient.kt:70-82` | 输入能力**始终声明 `withInput = true`**，因为是"手机提问时输入 socket 还不存在，问路由器必然答 false" | 问一个还没准备好的对象，然后把"false"当成能力缺失（这就是按键完全没反应的根因） |
| `HiCarVideoSink.kt:82-83` | `presenting = ready && visible && rendered > 0`，要**真的出过帧** | "socket 连上了" → "画面正常" |

---

## 4. 剩下的"软"处（2026-12-10 复查后：一处已修，一处仍未改）

两处都不是 12-09 那个 bug 的同类复现，但符合"单一信号被当成持续事实 / 未知被当成否定"的形状。
4.2 在 2026-12-10 的复查里改掉了——它只是归因错，不改变任何连接行为；4.1 仍未改，因为它会改变
可听行为，而下一轮是实车验证，这种改动应当先有需求。

### 4.1 导航播报标志没有上界（音频）

- 位置：`HiCarAudioSink.kt:127`（`navigationPrompts`）、`:215-229`（唯一写入点 `setNavigationFocus`）、
  `:236-238`（`promptAgeMillis`）、`:576-583`（`wantedStream`）。
- 机制：标志只在收到手机的 `navFocus: HICAR` / `HICAR_STOP` 时翻转。`streamForMedia` 在
  `navigationPrompt && !navigationSplit && 已过 250 ms` 时把**音乐 lane 移到导航声道**。
- 触发场景：手机在播报中途被杀掉导航进程、控制通道暂停但未断、或 `HICAR_STOP` 那一帧丢失。
- 后果：音乐 lane 会一直留在导航声道，直到这条控制连接结束（sink 的生命周期等于控制连接）。
- 为什么没改：加一个上界（例如 180 s）能把"无限"变成"有界"，但会让超长播报被硬切回音乐声道，
  属于用一次误判换另一次；该给多少、要不要给，应当在车上听过一次再定。

### 4.2 LocalOnlyHotspot 的"频段未知"被当成"频段不合格"（无线后备）——**2026-12-10 已修**

- 位置：`LocalOnlyHotspotManager.kt:91`（能读到实时频段时判 5 GHz，读不到时退回
  `configuration.bandLabel`）、`:126`（`frequencyMHz = liveRadio?.frequencyMHz`，读不到就是 null）、
  `HiCarAccessPoints.kt`（原来 null 频段与错误频段同一条拒绝路径）、
  `HiCarController.kt`（原来 `accepted = { frequency -> frequency != null && … }`）。
- 机制：读不到实时频段 → `frequencyMHz = null` → 控制器拒绝 → 日志 `settled on unknown MHz, not an
  accepted 5 GHz channel`、状态 `hotspot band`。
- 后果：在"实时频段读不到"的 ROM 上（注释里点名 Android 11/12 的 BYD 车机），LocalOnlyHotspot 这条
  后备**永远不可用**；而且失败原因被归到"频段不对"，实际是"频段读不出"。归因错了，下一步就会
  照着错的线索去改。
- **改法**：`accepted` 的入参改成 `Int`（不是 `Int?`），`open()` 先判 null 并单独记一行
  `started but did not report the frequency it settled on, so its band cannot be checked`；null
  **不**置 `bandRefused`，所以界面上不会再出现"频段不对"。行为上与原来一样会关掉这个后端去找下一个，
  区别只在归因——这正是原本"只是可读性"的那部分，产品决定（要不要接受未验证的 5 GHz）仍未做。

### 4.3 代码已经改对，注释还在教旧结论（已修）

- 位置：`HiCarReconnect.kt:166-177`（`HiCarConnectedPhones` 的类注释）。
- 问题：同一个文件里，`HiCarReconnectTrigger` 的注释记着 12-09 的实测"三个 profile 全空、手机随后
  就连进来了"，而下面这个类注释仍写着 `connectedDevices … covers "the phone is in the car"`。
  两句互相矛盾，而后者正是**导致那次误判的原话**。代码已经按新结论工作，注释却还在把旧结论传给
  下一个读它的人——这正是第 1 节"表达层"那个错误的翻版。
- 处理：只改注释（无行为变化），改成"空只代表没有这样的 profile 在线，不代表手机不在，调用方必须
  有第二个来源"。

---

## 5. 代码给不了的答案（必须上车）

| 待验证 | 代码里的依据 | 只有车能回答的 |
| --- | --- | --- |
| 反向拨号是否被手机接受 | `HiCarAutoReconnect.dial` + `adoptOutgoing` | 手机是回 `Service discovery failed` 还是接受连接 |
| `0xFDEE` 是否总在"找车"时发出 | `HiCarAdvertisementProbe.onAdvertiser` | 手机在无人点击时到底发不发、发几次 |
| 输出音量 5%/档的听感 | `HiCarAudioSettings.levelDb`（≤0 dB，与随速增益相加后一次 `HiCarPcmGain`） | 100%、50%、25% 在车内是否"明显小一档" |
| 拔插后的第二个会话 | `HiCarCableInsertion` + `portOn` 收口 | 12-09 已确认一次；连续拔插三次是否都成立 |
| `navFocus` 的 STOP 会不会漏 | 4.1 | 真实导航播报的频率与停止帧是否配对 |

---

## 6. 以后写这类状态的六条硬规则

1. **先问"我看不见的时候它是什么样"**，再写判断。任何一个"空/没有/失败"的回答，先问它是否等于
   "不存在"。
2. **每个"没有"都要能说清来源**：是"不存在"，还是"这个接口看不到"。两者在日志里必须用不同的词。
3. **观测量和结论分开命名**：`connectedOnProfiles` 不等于 `phonePresent`。变量名一旦写成结论，
   后面所有人（包括自己）都会按结论读。
4. **单一信号只用来"开"，不用来"关"**：进入某个状态可以靠一条证据；离开它必须有独立证据或上界，
   不能指望"另一条消息一定会来"。
5. **兜底默认值只能用于"继续跑"，不能用于"下结论"**：`orEmpty()` 之后不要直接判否。
6. **一条通知不是状态**：状态要有来源、有刷新、有失效条件。没有失效条件的状态位，迟早会停在错的值上。

---

## 7. 移植一条功能时怎么核对（2026-12-10 补）

主动回连是照着 OpenHC 做的，但只做出了"拨号"那一半：拨通之后这一侧只会应答，手机半秒就把通道关了
（`docs/HICAR_MIGRATION.md` 7.58）。对照表里 OpenHC 的能力被写成
`ACTION_ACL_CONNECTED → 按 SDP 拨手机的蓝牙控制服务`，验收点写成"日志里出现主动拨号"——**摘要本身就是错的，
于是实现照着错的摘要做，复查照着错的摘要验**。这与第 1 节第三层是同一件事：写下来的摘要会替代事实，
之后所有人都按摘要工作。

四条做法，都是这次踩出来的：

1. **顺着调用链读，别顺着文件名读。** 这条流程横跨三层：OS 广播 → 应用控制器 → `NearbySession(initiator = …)`
   → `RfcommClient`。只打开两端（事件处理和 socket 客户端）就动手，正好漏掉中间那个决定"谁先说话"的状态机。
2. **按"帧"清点，不按"文件"清点。** 把参考实现在这条流程上发出的每一样东西列出来——connectId、`TLV1/3/5`
   请求、命令 3、收到命令 4 之后拨出去的那条连接、之后的 Wi-Fi 标签——逐条问"我们发不发"。这次的答案是
   一样都没发，而这个差距在打开第二个文件时就看得见。
3. **用源项目的词去搜，别用自己的词。** 我搜"回连/主动连"，命中的全是 transport；真正的入口叫
   `initiator` 和 `requestAuthChannel`，这两个词在我们的代码里不存在，所以永远搜不到。先抄一份源项目的术语，
   再逐条对照。
4. **验收点写在帧上，不写在日志句子上。** "日志里出现主动拨号"是 transport 层的事实，它成立不代表功能成立；
   这条现在写的是"看到握手与命令 3/4"。
