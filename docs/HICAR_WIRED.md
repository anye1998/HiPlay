# 有线连接（USB CDC-NCM，用户态）

本文记录这一轮加入的有线链路：它做了什么、依据是什么、哪些部分验证过、哪些还没有。

> **状态（1.0）**：这条链路已经在这台车上端到端跑通（2026-12-04 与 2026-12-05，比亚迪宋 Plus /
> Android 10），画面、声音、麦克风上行都走在这条线上。下面是当初实现时的说明，第 99 行起有实车
> 那一次的记录。原先那句「整条有线链路没有在实车上跑过」已不再成立。

## 一、为什么要在用户态驱动

HiCar 的有线连接不是「第二个帧格式」，而是换了一条承载：

1. 车机通过 USB 控制请求把一段 91 字节的「车机信息」交给手机；
2. 手机按这段信息重新枚举成一块 **NCM 网卡**；
3. 手机按信息里的地址与端口拨车机，之后的 TCP 握手、认证、HiSight 与无线完全一致。

第 2 步之后，Linux 内核如果有 `cdc_ncm` / `rndis_host` 就会自动建出网卡。这台车机两项都加载了，
但 `huawei_cdc_ncm` 只绑定 `class 0xff / subclass 0x02 / protocol 0x16`（以及 0x46、0x76）的接口，
而手机枚举出来的是标准 CDC：控制口 `2/13`、数据口 `10`。**没有驱动认领它**，所以网卡不会自己出现。

于是这一轮的做法是：自己认领接口、自己搬包，用 `VpnService` 的 TUN 当网络端点。

## 二、链路组成

| 文件 | 职责 |
| --- | --- |
| `shared/.../hicar/HiCarWiredLink.kt` | 高层：监听插拔、发 91 字节车机信息、等待重新枚举、组装下面三件 |
| `shared/.../hicar/HiCarNcmUsb.kt` | USB 侧：选接口、切备用设置、`GET_NTB_PARAMETERS`、bulk 收发（实现 `NtbPort`）|
| `shared/.../hicar/HiCarNcmFraming.kt` | NTB16 组帧/拆帧、出向布局、参数解析、`SET_NTB_INPUT_SIZE` 的取值 |
| `shared/.../hicar/HiCarEthernet.kt` | 字节序、校验和、以太网头、ARP、IPv4 检查、以太网端点 |
| `shared/.../hicar/HiCarNcmDataPath.kt` | 两个搬运线程：bulk ↔ NTB16 ↔ 以太网 ↔ TUN |
| `shared/.../hicar/HiCarWiredVpn.kt` | `VpnService` + TUN 描述符（`poll` + 唤醒管道）|

数据流：

```
手机 ──bulk IN──▶ NTB16 拆帧 ──▶ 以太网端点 ──ARP 应答──▶ bulk OUT
                                      └──IPv4──▶ TUN ──▶ 内核 ──▶ TCP 4005/4006/4007
TUN ──IPv4──▶ 以太网端点加头 ──▶ NTB16 组帧 ──bulk OUT──▶ 手机
```

ARP 必须由我们应答：TUN 是三层设备，没有以太网头，内核也不会替它回 ARP；手机每条包之前都要
先解析车机地址，没有应答它一条也发不出来。

## 三、几个必须对的细节

- **地址一致**：91 字节信息里写的「车机地址 : 端口」就是手机要拨的地址，TUN 必须建在同一地址上
  （`192.168.66.100–254`，随机取一个）。两者不一致时手机连不上，而两边都不会报错。
- **NTB 布局**：NDP16 偏移是 `wNdpOutAlignment` 的整数倍，数据报偏移满足
  `offset % wNdpOutDivisor == wNdpOutPayloadRemainder`。手机报 4/0/4 时是 NDP16@12、数据报@28。
- **短帧补齐**：ARP 应答只有 42 字节，补齐到 60 并按 60 声明长度，否则有的对端整帧丢弃。
- **整包对齐**：块长正好是端点包长的整数倍时多补 1 字节，否则对端要等一个零长包才认为传输结束。
- **接收上限**：Android 9 以前单次 `bulkTransfer` 上限 16384 字节，手机报的块更大时要先
  `SET_NTB_INPUT_SIZE` 压下来，否则块被截断，看起来像「帧格式错误」。
- **关闭顺序**：先 `wakeup` TUN、等两个搬运线程退出，再关 TUN 与 USB。旧系统上并发关闭 USB 连接
  不安全，文件描述符关早了还可能被复用。

## 四、验证情况（如实）

**单元测试覆盖（`:shared`）**：`HiCarNcmTest` 19 个用例

- NTB16 组帧：签名、长度字段、NDP16 偏移、短帧补齐、整包补 1、拆帧回环；
- 坏签名/截断块在交出任何数据报之前拒绝；
- 出向布局按 4/0/4 与 8/0/8 计算，非法参数回退默认；
- `GET_NTB_PARAMETERS` 按文档偏移解析；接收上限与 `SET_NTB_INPUT_SIZE` 的决策；
- ARP 请求→应答的逐字节内容；给别的地址的 ARP 只计数不应答；探测帧忽略；
- IPv4 包投递时去掉以太网头；不是本机地址的不投递；TUN 出来的包加头；
- 校验和正负例；IPv6 帧按「不支持」处理而不是「格式错误」。

**实车上第一次插线（2026-11-27，宋 Plus 车机 + Mate 80 Pro Max）**：部分环节跑通了，整条没通。

| 环节 | 结果 |
| --- | --- |
| 91 字节 car-info | **被接受**：`car info 91 bytes -> 91 (address 192.168.66.178:4005)` |
| 手机重新枚举 | **发生了**：2 接口 → 3 接口（`/dev/bus/usb/001/012`） |
| 认出 NCM 布局 | **当时没认出**，日志写 `did not re-enumerate as NCM`，随后手机又退回 2 接口 |
| 新设备的 USB 授权 | **被拒**（`permission denied for /dev/bus/usb/001/013`）：重新枚举是新的设备对象，授权不会带过来 |

其中「没认出」这条，事后查明是我们自己的判断有漏洞，不是手机没切：

`awaitNcm` 用 `serialNumber` 过滤候选设备，而**刚枚举出来的设备还没被授权，读 serial 会抛异常**。
strict 比较于是把「正在等的那个设备」排除掉，循环空转到超时。已改成读不到 serial 时不排除
（`sameSerial`），并把等待上限从 8 s 放到 15 s。

另外这次日志把「接口数量」升级成**逐个接口的 class/subclass/protocol**，并在超时时列出端口上每个
华为设备及其布局（`CDC-NCM` / `RNDIS` / `CDC 但不是 NCM` / 厂商自定义）。下次插线日志能直接回答
「手机切到了什么」，不用再猜。

**仍未验证**：

- 手机切出来的 3 个接口到底是不是 CDC-NCM（上面的改动让它有机会被认出，但还没有一次成功日志）；
- 91 字节信息里的地址手机是否真的去拨；
- `VpnService` 授权对话框在这台车机上的样子、TUN 与 USB 线程的实际吞吐；
- 模拟器没有 USB host，以上一项都替代不了。

因此设置页里写明「还没有在实车上跑过」。有线现在**默认开启**，并且优先于无线（见下一节）；
关掉后插线只做诊断枚举。切换开关要重启接收端才生效（`HiCarWiredSettings`）。

> **现行结论（2026-11-29 19:52，0.2.29 / 48）**：上面四条疑问全部有了实车答案，整条已跑通。
> 日志 `hicar-log-20261129-195255.txt`：手机切到 `2/13 + 10/0` 的 NCM 布局、car-info 91 字节发出、
> 手机按 `192.168.66.108` 拨号、VPN TUN 起在 `192.168.66.108/24`、ARP 自答、DMSDP 与 HiSight 建链、
> 画面 1920×944、触摸与音频都在这条线上。设置页原来那句「还没有在实车上跑过」已改为已跑通。
> 下文按时间保留，作为排查过程记录；**不要再把这里当现状读**。

## 四点五、2026-11-28：与 OpenHC 逐项对照后改了什么

第二份实车日志（`hicar-log-20261128-175523`）里 car-info **根本没发出去**：请求了 USB 授权，
之后再没有任何授权结果，手机始终停在普通布局（接口 `06/01/01` PTP + `08/06/50` MTP，日志里没记 pid）。
拿 OpenHC 的 `HuaweiPhone` / `CarInfoSender` / `WiredSession` / `DeviceId` 逐条对：

| # | OpenHC 的做法 | 我们原来的做法 | 结论 |
| --- | --- | --- | --- |
| 1 | 只在产品号 **0x107D / 0x107E / 0x107F** 时发 car-info；0x5000（开着 USB 调试）不发并提示关掉 | 任何华为设备都发 | **改成「照样发」**：拒绝发送是拿别人的实测当这台手机的状态，日志里既没 pid 也没有 ADB 接口（FF/42/01），手机根本没开调试。现在的做法是任何非 NCM 的华为/荣耀设备都发，pid 与返回值原样记进日志——发错只是被手机忽略，不发则无从诊断 |
| 2 | block 里的 device id 是 `SHA-256(大写十六进制文本)` | 对 10 个原始字节做 SHA-256 | **真差异**：device id 与蓝牙握手不是同一个值，手机读到的是「不认识的车」 |
| 3 | 每次插入只发一次；发过后要拔线等 5 秒 | 每次 attach 广播都重试 | **真差异**：同一次插入里反复发，手机全部忽略 |
| 4 | 等 NCM 时排除切换前就存在的旧 NCM 设备 | 只按 serial 匹配 | **真差异**：新设备未授权时读不到 serial，候选被自己排除（11-27 的「没切成 NCM」） |
| 5 | 授权等待有超时，且用 `hasPermission` 复核广播内容 | 只等广播 | **真差异**：广播丢了就永远不动（11-28 的直接原因） |

### 授权对话框为什么一次都没回

`hicar-log-20261128-175523` 第 84、95 行两次 `asking the system for permission`，全文再无
`USB: permission granted/denied`，也没有任何 `car info` 行。两次请求都发生在 `onCreate` 里
（`receiver started 17:51:34` 之后紧接着就去要设备），此时本应用的窗口还没显示。USB 授权框是
一个系统 Activity，Android 10 的后台启动限制会把这种请求静默丢掉——既没有对话框，也没有回调。

现在的处理：`HiCarWiredLink.setHostVisible()`，由 `HiCarHostActivity.onResume/onPause` 驱动。
窗口不可见时请求排队并记一行日志；可见后立刻发第一次，之后每 4 秒最多补一次，共 3 次；
每次请求都记 `ask N/3, window visible|hidden`，超时行会带上总共问了几次。

现在的实现：`PhoneMode`（pid 与接口，只作描述）、`HiCarCarInfo` 统一派生 device id（有单测）、
`maySpendThisPlug()` 一次性门控、`awaitNcm(stale)` 按设备名排除旧设备、`handOver()` 广播 +
每 250 ms 轮询 + 60 秒超时 + 窗口可见才提问。car-info 发送重试 3 次、间隔 300 ms，返回字节数
必须等于 91。

**还没对上的**：OpenHC 的「插线时不再弹窗」靠的是**清单里给 USB 过滤器挂一个 activity 别名**，
系统弹「要用 OpenHC 打开吗」时带「默认使用」勾选，勾一次以后系统当场授权。我们目前只有 receiver，
那条链走不通，所以每次插入仍要在车机屏幕上点一次「允许」。这是下一轮要做的。

### 四点六、19:21 那份日志：手机确实切成 NCM 了，卡在 TUN

第三份日志（`hicar-log-20261128-192117`）把上一节的两个猜想都终结了：

```
wired: already on the port (... pid=0x107e, 2 iface: 06/01/01, 08/06/50) — a product id OpenHC measured as answering the block
wired: asking the system for permission ... (ask 1/3, window visible)
USB: permission granted
wired: car info 91 bytes -> 91 (address 192.168.66.155:4005)
USB: device attached (001/017, pid=0x107e, 3 iface: 02/0d/00, 0a/00/01, 0a/00/01) — already CDC-NCM
wired: the phone switched to the NCM layout
```

- **pid 是 0x107e**，不是 0x5000：「是不是开着 USB 调试」这个问题到此为止；
- 窗口可见后授权框正常弹出、`91 -> 91` 被接受、手机重新枚举出 **CDC-NCM 控制口 + 两个数据口**；
- 也就是说，权限时机、car-info、枚举识别这三段现在都通了。

卡住的是接着的两行：

```
USB NCM: could not open /dev/bus/usb/001/017; another app may hold it
wired: no tunnel, so the cable carries nothing
```

两件事：

1. **NCM 是新的设备实例，授权不继承。** 切换后立刻 `openDevice`，而 017 这个实例的授权还没到，
   于是报成「另一个应用占着」——误导。现在 `openAndRun()` 先查 `hasPermission`，缺就走 `handOver()`
   申请，不再把「没授权」说成「被占用」。
2. **VPN 授权还没给过。** `VpnService.prepare()` 仍返回授意 Intent，`HiCarWiredVpn.open()` 直接返回
   null，而那句原因只写进 `android.util.Log`（导出的报告里看不到），所以报告里只剩「no tunnel」。现在：
   - 授权框在 `onResume` 时**提前**弹出（赶在手机切换之前），答案经 `onVpnConsentResult()` 回到链路；
   - 已经打开的 NCM 口**保留**，授权通过后从 `beginCarrying()` 继续，不必拔插；
   - `VpnService` 自己的日志经 `logSink` 进会话日志（`VPN: tunnel at ...` / `establish returned null`）。

顺带修掉一个竞态：`startOnWorker()` 原来在忙时**直接丢弃**新步骤，于是「切换失败那一秒恰好到的
授权回调」会被吞掉。现在改为排队（最多一项，新的覆盖旧的）。

**仍是未验证**：TUN 起来之后，手机是否按 car-info 里的地址拨 TCP、ARP 是否被正确自答。
这份日志里 `connections=0`（手机完全没拨），符合「网卡没通所以 HiCar 不发起」。

### 四点七、不再按日志打补丁：把 OpenHC 的有线链路整条搬过来

前三份日志暴露的问题，都是「我按现象修、参考项目按整套流程跑」的差距。这一轮改为逐文件对照
`platform/.../usb/*` 与 `platform/.../net/*`，只补真实的差异，不再推测。清单如下（左＝OpenHC 实测通过的
做法，右＝这次改成的样子）：

| # | OpenHC | 我们原来的 | 现在 |
| --- | --- | --- | --- |
| 1 | `bindService`（`BIND_AUTO_CREATE`）起 VpnService：**安卓 8 起后台 `startService` 会被拒** | `startService` | 改成绑定；`HiCarWiredVpn.open()` 等 binder、建 TUN、失败逐句说明 |
| 2 | TUN 只放本应用（`addAllowedApplication`）、IPv6 走原网络（`allowFamily`）、只路由手机网段 | 无 allowed application | 三条都照写 |
| 3 | **先确认 VPN 授权，再发 car-info**（每次插入只响应一次，不能浪费） | 先发 car-info，发现没授权已经用掉一次插入 | `bring()` 第一步查授权，缺则弹框并**保留这次插入** |
| 4 | NCM 就绪时，授权框一出现就**同时建 TUN** | 拿到授权后才建 | 先申请授权，接着建 TUN；授权结果回来直接收发 |
| 5 | NCM 口打开顺序：抢占控制口+数据口 → 读 NTB 参数 → 切备用 0 → **在备用 0 下发 SET_NTB_INPUT_SIZE** → 切到带端点的备用设置 → 读掉一条连接通知 | 先切备用设置再发 SET_NTB_INPUT_SIZE，且不读通知 | 顺序照搬；新增中断端点读 16 字节通知 |
| 6 | `bulkTransfer` 用耗时区分「超时」和「设备没了」 | 一律当超时返回 0 | 超时 0、错误 -1 |
| 7 | 每秒扫一次设备列表（有的车机不发插入广播） | 只靠广播 | `pollPort()`：1 s 扫一次，只处理没试过的设备 |
| 8 | 清单里给 `USB_DEVICE_ATTACHED` 挂 **activity-alias**，系统才给「默认使用」，勾一次以后**免授权框** | 只有 receiver，永远没有「默认使用」 | 新增 `HiCarUsbAttachAlias`（`usb_device_filter.xml`）+ `HiCarWiredAttach` 随有线开关启停 |
| 9 | 系统自动授权比插入广播晚几十～150 ms，先等 800 ms 再弹框 | 立刻弹框，多一个框 | `HiCarWiredAttach.graceMillis()`：开着别名时先等 800 ms |

第 8 条是「插线免点击」的关键：授权按设备实例记，手机切成 NCM 是另一个实例，所以没有别名时每次插入
必然弹两遍框。装上这一版后第一次插线，系统会问「要用 HiCar 打开吗」，**勾上「默认使用」**，之后不再问。

`HiCarWiredLink` 里那条「窗口不可见就排队」的逻辑保留（11-28 那份日志的授权请求确实是在 onCreate 里
发出去、被系统丢掉的）；`startOnWorker()` 的排队也保留，但**不再有任何以 pid 判定「手机开没开调试」的闸门**。



## 五、与无线的关系：有线优先

有线与无线共用同一条上层链路：控制/业务 TCP 端口、DMSDP、HiChain、HiSight 都不变。有线只是把
「手机怎么到达车机」从 5 GHz 热点换成一根线。所以有线的风险集中在本轮新增的文件，不影响
已经实车验证过的无线路径。

仲裁由 `HiCarTransportArbiter` 表达，规则只有四条：

| 事件 | 之前 | 动作 |
| --- | --- | --- |
| 数据线开始搬包 | 无线 | 关掉热点、无线 DMSDP、HiSight、音频；在 `192.168.66.x` 上重开三个端口 |
| 数据线开始搬包 | 有线 | 只按新地址重绑（重新枚举会换设备对象） |
| 拔线 | 有线 | 关掉有线端口，重开一轮无线（重新广播 + 等手机） |
| 拔线 | 无线 | 什么都不做 |

几点是刻意的：

- **蓝牙那一半不跟着断**。手机无论走 Wi-Fi 还是走线，都先在 0xFE35 上做 HiChain；所以有线接管时
  只拆「数据面」，RFCOMM 记录、广播和会话密钥都留着，否则手机还得重新走一遍发现。
- **有线时不发 Wi-Fi 凭据**。`servesWifiFollowUp = false`，控制口的 kind 4/33 帧只记日志不应答：
  没有热点，就不该交出任何网络信息。
- **有线时不等人**。无线那条路径会为了热点懒开等最多 30 秒（`awaitNetwork`）；有线没有热点要等，
  所以直接跳过，否则这个线程会被白等一轮。
- **有线期间不回连、不重启无线回合**。`scheduleReconnect` 在有线接管时只记日志：为了一条没在用的
  路径去拆正在出画面的回合，是这里最贵的错误。
- **按钮只管无线**。首页的按钮在无线开着时是「停止无线」，关掉后是「开始无线」；有线连接由数据线
  自己维持，按它不会中断画面。会话页的「停止」仍然是全部停止。
- **端口绑在隧道地址上**，不是热点地址；对端校验放宽到「同一 /24 内的另一台主机」，因为手机在这条
  链路上是自己选地址、只在 ARP 里报一次。

**这一节全部未实车验证**：手机插线后是否真的按 91 字节信息里的地址拨号、有线会话是否接受
`192.168.66.x` 上的 DMSDP、以及「无线正在投屏时插线」时手机是否愿意迁移过来，都要上车才知道。

## 六、来源

帧格式、ARP 规则、TUN 关闭顺序与 91 字节车机信息的字段布局来自 GGBondLab/OpenHC 0.2.0
（`platform/net/*`、`platform/usb/*`，GPL-3.0-only）。本项目同为 GPL-3.0，移植保留来源说明。

### 四点八、21:23 那份日志：线通了、手机拨进来了，被我们自己的监听拒绝

第四份日志（`hicar-log-20261128-212309`）证明前两节的移植是对的：

```
wired: NTB formats 0x3, in max 16384, out max 3568 ...
VPN: tunnel at 192.168.66.227/24, mtu 1500; only this app and only that subnet
wired: carrying packets at 192.168.66.227/24; the phone should dial 192.168.66.227:4005
wired: first block from phone 190 bytes
wired: first arp reply 192.168.66.28
DMSDP: network connection from 192.168.66.28 before authentication; refused
```

隧道、ARP、NTB 收发、手机拨号——全部通了。最后一行才是失败点，而且是我们自己拒绝的。

根因在 OpenHC 的 `ControlLink.kt` 第一段注释：

> 有线：控制监听开在 carInfo 里的端口（通道 6），手机在控制通道上请求业务 19 做认证。
> 无线的 WiFi 阶段：……认证已经在蓝牙上做完，会话密钥直接交给编排器。

也就是说：**有线时 car-info 里的端口不是 DMSDP 端口，而是 nearby 控制通道**。手机连上后在这条 TCP 上跑
整套 nearby 握手，请求业务 19（认证）→ 车机新开一个 TCP 口 → HiChain 在那条 TCP 上跑 → 再请求
业务 20（DMSDP）→ 车机回入口端口。全程不走蓝牙。我们的代码沿用了无线模型（蓝牙做 nearby、TCP 端口
直接是 DMSDP），于是 4005 上是 `HiCarDmsdpEndpoints`，未认证即拒绝——手机一拨就撞墙，随即放弃并
退回普通模式（日志里紧跟的 `device detached`）。

已移植（`HiCarCableControl`，照 `NearbySession` 的 USB 分支，9 个单测）：

1. 连接建立后车机**先发** connectId 帧（kind 0 / TLV 15，6 位十进制）；
2. kind 0：版本、摘要、加密开关照蓝牙那套应答（`HiCarChannelNegotiator`：版本 2、本机 deviceId、加密 0）；
   TLV 7（手机要车机蓝牙地址）回 TLV 8；
3. kind 2 / 4 的 TLV 3（建 socket）：业务 19 → 新开 TCP 监听并回端口；业务 20 → 回入口端口 4006，
   **没拿到密钥前先把请求扣住**，密钥一到由认证线程直接写回（读线程此刻正阻塞等手机，不能靠它）；
   不含 TCP 的协议、未知业务、开不出端口 → 回状态 1 / 端口 0；
4. 认证端口收到的连接交给与蓝牙业务通道**同一个**状态机（`serveStreams`，`cable = true`）；
5. 线路模式下 `HiCarDmsdpEndpoints` 不再绑定 4005（`servesNetworkPort = false`），只绑 4006/4007。

**仍是未验证**：① 手机在线上是否接受「加密关」的应答——蓝牙上它接受，线上 OpenHC 是回显手机请求
并真加密（需要身份资产里的 nearby 密钥，本仓库没有）；若手机坚持加密，日志会出现
`cable: an encrypted control frame arrived`，那时需要把密钥材料补进来。② HiChain 在 TCP 上跑完后，
手机是否直接拨 4006/4007。

### 四点九、22:21 那份日志：nearby 握手整体跑通了，卡在设备握手声明的是「有线」

第五份日志（`hicar-log-20261128-222101`）：

```
wired: first block from phone 258 bytes
cable: control channel connected (peer 192.168.66.47); connectId sent
cable: the phone asked for encryption=2; answered off
cable: the nearby handshake is complete
cable: the phone asked for a socket (channel 6, business 19 "hicarAuth", protocol 1); authentication port 41419
HiCar business channel connected (peer 192.168.66.47)
HiCar in: oper_type=1 message=-1 keys=…,has_pin,usb_connection 356B {"_launcher":true,…}
HiCar protocol stopped: usb connection
```

也就是说：控制通道、connectId、参数应答、业务 19 建端口、手机连上认证口、握手信封到达——**

**全通了**。死在我们自己的一行判断上：

```kotlin
if (data.optBoolean("usb_connection", false)) throw HiCarWireException("usb connection")
```

这行是**无线时代**的守卫：那时只有蓝牙一条路，手机若声明 `usb_connection=true` 就是两边对不上。
现在有线是主线，手机在线上**必然**声明 `usb_connection=true`，于是握手刚到就被自己掐掉，日志只剩
`usb connection` 四个字。

对照 OpenHC `HiCarAuthSession.onHandshake`：`usb_connection` 是**会话属性**，不是错误——

| 项 | 有线 | 无线（蓝牙 RFCOMM） |
| --- | --- | --- |
| 手机握手里的 `usb_connection` | 必须是 `true` | 必须是 `false`，否则按 UnsupportedConnection 失败 |
| 车机应答外层 `usb_connection` | `true` | `false` |
| 应答 `pin_code` | 手机 `has_pin=true` 时**由车机下发**（屏幕上那 6 位） | 不下发（手机从二维码/手输拿到） |

改了 `HiCarIdentityExchange`：新增 `usbConnection` 与 `pinCode`，按上面那张表应答；两边声明不一致时
抛出带具体值的错误（`the phone declared usb_connection=… but this session is …`），并把手机的
`has_pin` / `usb_connection` / `version` 写进日志——这一行正是上一份日志缺的东西。

**下一个断点应该是**：`HiCar handshake: has_pin=true usb_connection=true version=A_0` →
`HiCar handshake: the phone asked for a code; the one on screen is being sent with the answer` →
HiChain 在 TCP 上跑出 32 字节密钥 → 扣住的业务 20 请求被回以端口 4006 → 手机拨 4006/4007。

## 七、2026-12-08：拔掉数据线、再插回去，什么都没有发生

用户实述：有线连上以后拔掉线，连接中断（正常）→ 再把线插回去，**没有任何反应**，只有把应用从后台
杀掉重进才恢复。

这不是"偶发"，是代码里三条各自独立的死路叠在一起，而且三条**都只写日志、不重试**，所以从驾驶位看
就是"什么都没发生"：

| # | 死路 | 为什么看起来像没反应 |
| --- | --- | --- |
| 1 | `usedThisPlug` 是布尔值：一次插入发过车机信息后恒为 `true`，`maySpendThisPlug()` 只在"拔线后满 5 s"才放行，**不满就直接 `return false`** | 拔了线马上插回去（人手正常速度就是 1–3 s）→ 拒绝，只留一行日志 |
| 2 | 拒绝之后**没有任何东西会再试**：`tried` 里已经有这台设备，`pollPort` 跳过它；插入广播只来一次 | 线插着，应用在等一个永不会再来的事件 |
| 3 | 打开过的 `port` 只在 `teardown` 里清空，而 `pollPort` 的守卫是 `port != null → continue`；一旦某次插入留下一个"设备已经不在总线上"的端口，**后续每一次插入都被这一条跳过** | 同样：线插着，程序不动 |

第 1 条还有个细节：`unpluggedAt` 只在 `usedThisPlug == true` 时记录，而"同一插入里第二次 `bring()`
（广播一次、1 s 后的轮询又一次）"会让 `usedThisPlug=true` 但 `unpluggedAt=0`，此后**无论等多久都拒绝**。

### 改法

规则本身抽成了纯逻辑 `HiCarCableInsertion`（有单测），`HiCarWiredLink` 只负责执行：

- **按设备名区分插入**：内核为每次插入分配新的 `/dev/bus/usb/00X/00Y`，名字不同就是**新插入**，直接放行；
  名字相同才看时间。这样 90% 的重插不需要等。
- **该等就等，不该拒就拒**：同一插入、线拔掉又插回、但还没满 5 s（手机在复位，早发会被忽略）→
  `Verdict.Wait(剩余毫秒)`，在载体线程上**睡完再发**，并记一行
  `wired: holding the car-info block for 3800ms — …；the insertion is not spent`。只有"同一插入、
  线从没拔过"才拒绝，并把 `unplug` 的提示写进日志。
- **插入识别随端口一起清**：`portOn` 记录端口属于哪台设备；`openAndRun` 发现它已不在总线上就丢掉重开，
  `pollPort` 的守卫因此不会再被一个死端口永久占住。
- **拔线时把这一轮的痕迹擦干净**：`tried` 里删掉这台设备（内核会复用设备名）、等待授权的
  `pendingDevice` 若已不在总线上就清掉（否则后续插入被它挡最多 60 s）、`bring()` 进来先
  `teardown` 掉上一插入留下的 `path`/`port`，并明确拒绝"线已经在传包时又来了一台设备"。

### 下次上车怎么确认

拔线 → 插回，日志应出现（顺序固定）：

```
USB: device detached (…)
wired: the port is free; a phone plugged back in is driven again with a fresh car-info block
USB: device attached (…)
wired: car info may be sent — /dev/bus/usb/001/00X is a new insertion (the block went to /dev/bus/usb/001/00Y)
wired: car info 91 bytes -> 91 …
```

若重插太快，第二行会是 `holding the car-info block for …ms` 而不是 `may be sent`，随后仍应出现
`car info … -> 91`——**关键是有下文**，而不是停住。

### 实车复核（2026-12-09）

同一条日志里拔插走了一次完整流程，与上面预测的顺序一致：

```
USB: device detached (/dev/bus/usb/001/028, vid=0x12d1, pid=0x107e, 3 interface(s) …)
wired: the port is free; a phone plugged back in is driven again with a fresh car-info block
USB: device attached (/dev/bus/usb/001/029, vid=0x12d1, pid=0x107e, 2 interface(s) …) — a product id OpenHC measured as answering the block
wired: car info may be sent — /dev/bus/usb/001/029 is a new insertion (the block went to /dev/bus/usb/001/027)
wired: car info 91 bytes -> 91 (address 192.168.66.190:4005)
```

之后手机重新枚举成 NCM（`/001/030`）并建起第二个会话，手机地址变成 `192.168.66.54`。
**「拔线后必须杀掉应用才能重连」这一条到此为止**；日志里没有出现 `holding the car-info block`，
说明这一次重插的间隔已经超过手机的复位时间，走的是「新插入立即发」那条分支。

## 八、2026-12-10 22:02：手机自己退出了 NCM，我们却把它记成了"拔线"

这份日志（`hicar-log-20261210-220215.txt`，1.0.6 / 74）里，有线会话在 1 分 15 秒左右自己断了，
重插之后恢复。当时的判断是"线接触不良"，那是错的。

### 8.1 两次 detach 的行序正好相反，这就是判据

**手机退出（这次）**：

```
HiSight: video receive ended (SocketException)
HiSight: session ended (Software caused connection abort)
DMSDP: module 3, type 110, 1 byte
DMSDP: module 3, type 0xFFFFFFFF, 命令 105, 4 bytes
DMSDP: SET_PARAMETER, 31 bytes
speaker: the phone ended the audio session
USB: device detached (001/007, 3 接口 02/0d/00, 0a/00/01, 0a/00/01)
```

视频 socket 断了之后**还能收到手机的三条 DMSDP 消息**，最后一条是手机主动结束音频会话。
线要是拔了，这些消息根本到不了。所以顺序是：手机关视频 → 发通知 → 结束音频 → **最后**才退
USB 配置（3 接口 NCM → 2 接口 PTP+存储），退配置必然重新枚举，于是我们看到 detach。

**真正拔线（同一份日志末尾）**：

```
USB: device detached (001/010, 3 接口 …)
wired: stopped …
HiSight: session ended (SocketException)
HiSight: video receive ended (SocketException)
```

detach 在最前，socket 错误全在后面。**行序就是判据，不需要猜。**

### 8.2 为什么恢复花了二十秒

| 时间点 | 发生了什么 |
| --- | --- |
| 302 | 手机退配置，detach |
| 313 | 手机自己回来（008，PTP+存储） |
| 316 | 我们发 car info，开始等 NCM |
| 322 | 008 又消失（手机还在切） |
| 324 | 手机以 009 回来 |
| 332 | **等满 15 秒**才超时 |
| 334 | 这时才给 009 发 car info |
| 337 | 手机切到 NCM（010），恢复 |

根因是 `awaitNcm` 只问"有没有新的 NCM 设备"，**不问"我等的那台还在不在"**。008 在 322 就没了，
它照样把唯一的载体线程占满 15 秒；009 的 car info 排在这 15 秒后面（`the carrier is busy; this step
is queued until it is free`）。**第一次 car info 白等，第二次才生效。**

### 8.3 1.1.1 改了什么

- **`HiCarCableSwitch` + `awaitSwitch`**：每次看总线时，除了"有没有新的 NCM"，还判断"发块的那台还在不在"。
  不在就立刻换到接替它的设备，而不是等满 15 秒。最多三轮（`SWITCH_ROUNDS = 3`），
  给接替者 3 秒出现的时间（`MOVE_WAIT_MS`）。这套判断是纯函数，7 条单测覆盖。
- **detach 不再断言拔线**：改为陈述证据——"这条链路赖以建立的设备离开了端口：拔线，或手机换了 USB 配置"。
  紧接着的 attach 如果是非 NCM，会补一句"所以是手机改了 USB 配置，不是线动了"。
- **`HiCarPortLayout`**：`06/01/01 + 08/06/50` 现在说成 "PTP and mass storage (the phone's normal USB
  mode, not switched)"，不再笼统叫 "vendor-specific"（9 条单测）。
- **`HiCarNetworkWatch`**：有线在跑时记录默认网络变化（`net: the default network is now Wi-Fi …`）。
  22:02 之后第一个疑问是"是不是车机刚连上手机热点"，而日志里没有任何网络事件，无法排除。
- **未知设备消息留指纹**：`module 3 type 0xFFFFFFFF` 这类读不懂的消息，现在会带上命令号与
  最多 16 字节的十六进制（`device command 105, 4 bytes; no decoder in this build [6e 01 03 00]`）。
  手机退出时那条 4 字节很可能就是原因码，以前被记成 "ignored" 丢掉了。

### 8.4 下一次读这份日志

恢复应该长这样，从手机消失到重新握手在 2–3 秒内：

```
USB: device detached (…) — the device this link was built on left the port …
wired: it came back as PTP and mass storage (the phone's normal USB mode, not switched) — so the phone changed its own USB configuration; the cable did not move
wired: car info 91 bytes -> 91
wired: the phone re-enumerated as /001/009 while the switch was in flight; the block goes to that one …
wired: the phone switched to the NCM layout (…) — already CDC-NCM
cable: control channel connected (peer 192.168.66.x); connectId sent
```

如果看到 `the phone left the NCM layout again and came back as …, still not NCM; stopping after 3 attempts`，说明手机退出后
不再接受第二次邀请——那就真的只能拔插，这条结论要写进 README 的已知限制，而不是继续猜。
