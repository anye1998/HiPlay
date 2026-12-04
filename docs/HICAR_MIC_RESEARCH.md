# 麦克风：fork 与 DiPlay 里值得借的东西（2026-12-04）

用户现象：在车上喊语音助手 → 手机提示「麦克风调用失败」→ HiCar 自己退出。
0.2.40 已经修掉了「退出」（`mic1` 里不再抛 `HiCarWireException`）和传输方式（改成手机连我们的 TCP）。
这一轮去翻 OpenHC 的 fork 与比亚迪专用的 DiPlay，找的是**还能少上车几次**的东西。

结论先写：**没有哪个 fork 改过 `mic1` 的协议**。fork 里改麦克风的都是并发/生命周期上的修补；
真正对「车机麦克风到底有没有声音」有帮助的是 DiPlay 的采集判定（两秒后看实时率和峰值）。
本轮据此重做了格式协商、采集回退与自检，另外补了一条**不需要手机和麦克风的回环测试**。

## 一、fork 盘点（怎么筛的）

`GGBondLab/OpenHC` 现在 100+ 个 fork，绝大多数只是跟随上游。用 Git tree 的 blob 指纹和上游
`5acc74f`（2026-11-26）逐一比对，**只有 6 个 fork 的树和上游不同**：

| fork | 改动文件 | 提交看点 | 动过麦克风吗 |
| --- | --- | --- | --- |
| `DongShull/CarO` | 1163 | 投屏延迟、音频焦点、CarPlay 扩展模块 | **是**（并发与线程） |
| `LinkeZhang/OpenHC` | 366 | 鸿蒙 4.2 / 安卓 6-9 适配、控制连接上的声音 | **是**（无线路径没接上采集） |
| `lu-xiaoliang/OpenHC` | 225 | 对齐比亚迪定制版、重连差异、播放缓冲 | 否（只动下行声音） |
| `nxcare/OpenHC` | 58 | 开机启动策略测试 | 否 |
| `joezhou11/OpenHC` | 26 | 上传文件 | 否 |
| `riyueGHB/OpenHC` | 5 | CI | 否 |

其余（`USTHzhanglu/OpenHC-NetaL`、`zero-sx`、`wang-junda`、`huyy2`、`qianbaidu4505`、`MrLychee`、
`andy20082002/OpenHCar`、`1632631158` 等）的 `pushed_at` 虽然晚于上游，tree 与上游**完全一致**，
说明只是重推或只动了 ref，没有可看的内容。

## 二、`DongShull/CarO`：四个修补，三个照搬

`MicSession` 与上游一字不差，改的全是外围：

1. **`MicCapture.start/close` 竞态**：`start()` 在开 `AudioRecord` 之前就置 `started=true`，若此时
   `close()` 已经跑过，采集线程会起来对着一个已释放的 recorder 读。CarO 加了 `closed`/`loopActive`，
   在锁内决定「还起不起线程」，起来了再取消就 `stop()` + `releaseAll()`。
   → **照搬思路**：我们的采集线程归采集自己所有，`stop()` 只关 socket，由采集线程释放 recorder。
2. **`MicAacEncoder` 不是线程安全的**：CarO 给 `encode` 加锁、`closed` 加 `@Volatile`。
   → **照搬**：我们的 `HiCarMicAacEncoder` 只在采集线程用，但 `closed` 仍是 `@Volatile`。
3. **`MicInput` 没开麦也建线程**：上游为每个连接建一个单线程执行器，哪怕这台手机从不要麦克风；
   `close()` 之后再投任务会抛 `RejectedExecutionException`。CarO 改成用到才建、`close` 里接住拒绝。
   → **不适用**：我们的 `HiCarMicrophone` 没有后台执行器，采集就在 accept 线程上，连接结束即返回。
4. **`MicPacketizer` 减少分配**：从「拼一个 `plain` 再 `seal`」改成「按最终长度分配、就地加密」。
   → **不照搬**：每 20 ms 一次的小对象，实测不影响；改它会把加密路径拆成两套，风险大于收益。

另外 `strings_mic.xml` 里能看到上游本来就有「麦克风能力声明（调试）」开关：声明 16k 单声道 PCM
（默认）或「不声明能力」。**这条很重要**——它说明「声明」只影响手机协商的起点，不是保证。

## 三、`LinkeZhang/OpenHC`：两个坑，一个已经踩不到

- **无线路径一直没声明麦克风**（408）：`WirelessReceiverConfig` 只透传了 `audio`，没传 `mic`，
  无线连的时候车机从没跟手机声明过麦克风；有线正常。**同一个坑的另一半**：410 之前无线路径只创建了
  `MicInput` 却没调用 `attach()`，采到数据一个字节都没送出去。修好后实测日志是
  「送出 3731 包 2548273 字节、约 74620ms 声音」。
  → 我们只有一套链路（`HiCarController` 建 `HiCarMicrophone` + `HiCarMicrophoneControl`），不存在
  两套配置各写各的；但这条提醒了一件事：**声明、采集、发送是三件独立的事，任何一件没接上都表现为
  「麦克风调用失败」**。我们的自检按钮正是把「采集」这件事单独拎出来测。
- **通话音频根本不过 DMSDP**（实测三次，有线两次无线一次）：手机发来通话焦点、`callState=2`，
  通话期间投屏通道里一个音频包都没有，挂断后恢复；额外声明 5 种服务类型手机一个都没碰。通话走蓝牙
  HFP/SCO，而这台车机的蓝牙栈把手机 SDP 记录截断了（`sdpu_build_partial_attrib_entry len 662 exceeds
  SDP_MAX_ATTR_LEN`），所以通话声音只能留在手机上。
  → 对我们有直接意义：**`mic1` 这条上行服务的是「录音」（语音助手、语音消息），不是通话**。
    再把麦克风问题当成「通话声音」去查会走错方向。

## 四、`lu-xiaoliang/OpenHC`：比亚迪定制，但没动麦克风

它对齐的是比亚迪定制版的连接/界面（精简有线、重连差异化、来电窗口无障碍、高德模式），
`MicSession`/`MicCapture` 与上游一致。可借的是它的实车结论（0.2.7）：「比亚迪车机（安卓 10）+
纯血鸿蒙手机实车：有线、无线」——和我们的车同一类，说明**上游这套 DMSDP 在这类车机上是通的**，
麦克风不通只可能是声明/采集/格式中的一环。

## 五、`shihabal3amri/DiPlay`：真正值钱的两件事

DiPlay 是我们的上游项目（同为 `com.shilapi.xcertplay`），做 CarPlay，专门适配比亚迪。
它的麦克风是 Opus/AirPlay，协议上不能照搬，但**判定与音源选择**可以：

1. **`MicrophoneCaptureCheck`（#1172）**：采集开始约两秒后判一次——
   - 实时率 = 实际字节 /（采样率 × 声道 × 2 × 经过时间）；低于阈值判 `slow-capture`；
   - 峰值全 0 且音频模式是 `MODE_IN_COMMUNICATION` 判 `silent-capture`。
   实测证据：2023 凯美瑞车机（MTK ac8257 / 安卓 9）上 `VOICE_COMMUNICATION` 48 kHz 只给到
   1/3～1/6 实时（约 16k/8k 样本每秒，是声码器的速率），而且别的应用占着麦克风时样本全是 0。
   → **这是我们最该借的一条**：它把「看起来开好了、其实没声音」变成一行可读的结论。
2. **音源选择与回退**：
   - 吉利/领克车机（`geely_fx11`）**只为 voice-communication 音源打开麦克风**，它的
     voice-recognition 音源录到的是静音 → 这类车机用 `VOICE_COMMUNICATION`；
   - 反过来，**车机处于通话状态时 `MIC` 会被静音**，DiPlay 在通话里改用 `VOICE_RECOGNITION`；
   - 建 recorder 抛异常时 `VOICE_RECOGNITION` → `VOICE_COMMUNICATION` 兜底；
   - 还有「没有数据就重开」的 `restart`（#644：第一次读失败要重启）与有界回退（#360）。
3. 采样率按用途分：Siri（语音助手）16 kHz，通话 48 kHz（#120、#61）。我们用 16 kHz 单声道，
   与语音助手这一路一致。

## 六、这一轮改了什么（0.2.41）

### 1. 格式跟着手机走，不再假设

`HiCarMicFormat` 解析 `ParaAudio`（`SampleRate/Format/ChannelNum/Codec`，`;` 或 `,` 分隔、名字不分
大小写）。两个编号方向**相反**，代码里也写在注释里：

| 位置 | 字段 | PCM | AAC |
| --- | --- | --- | --- |
| 手机的 `ParaAudio` / `AudioParameter` | `Codec` | **1** | **0** |
| 我们的 `OPTIONS` | `Codec`（压缩标志） | **0** | **1** |

- 手机没说（没有 `ParaAudio`）→ 用我们声明的 `2102`（16 kHz 单声道 PCM）；
- 手机说了我们做不到的（24 位、>48 kHz、>2 声道、未知编码号）→ 记一条日志，按声明的格式回，**仍然回 200**；
- 手机中途用 `AudioParameter` 改格式 → 回 200，**在既有连接上重启采集**（socket 不动）。
- 要 AAC 时用 `HiCarMicAacEncoder`（MediaCodec AAC-LC，32/64 kbps）+ `HiCarMicAdts`（7 字节头），
  PT 96 单包；这块只在「手机不认 `2102`」时才走，是兜底而不是主路。

### 2. 采集：音源回退 + 两秒判定

`HiCarMicSource` 把 `AudioRecord` 藏到接口后面，顺序是
`VOICE_COMMUNICATION`（车机回声消除走这条）→ `VOICE_RECOGNITION`（不过 AGC/降噪，语音识别更喜欢；
有的车机通话态只有它不静音）→ `MIC`（兜底，但有的车机通话态会静音）。

`HiCarMicCaptureWatch` 是 DiPlay 那条判定的移植（纯逻辑、可单测）：开始 300 ms 不测，随后 1.5 s
记账，低于 50% 实时判 `slow-capture`，峰值全 0 判 `silent-capture`。判坏就换下一个音源重开，
每次判定连峰值一起写进日志。

### 3. 自检按钮（诊断 › 麦克风自检）

不需要手机：开同一套 recorder、同一个格式，录两秒，逐个音源试，给出结论：
- 「麦克风正常：峰值 8123/32767，101% 实时，音源 VOICE_COMMUNICATION」
- 「麦克风没有声音：VOICE_COMMUNICATION、VOICE_RECOGNITION、MIC 都只录到静音（峰值 0）」
- 「采集跟不上：最好 18% 实时（…）」
- 「打不开录音：16 kHz 单声道被所有音源拒绝」
- 「没有录音权限：先在「声音 › 麦克风」里打开…」

模拟器实测（MuMu 无真实麦克风）：三个音源都能打开、78% 实时、峰值全 0 → 判「没有声音」，
与预期一致；这也证明整条判定路径在真实 `AudioRecord` 上跑得通。

### 4. 假手机回环测试（`HiCarMicLoopbackTest`）

用真 `ServerSocket` + 真加密 + 假 recorder，把手机那一侧演出来：触发 → SETUP → 连端口 → 读帧 →
解密 → 校验 RTP 头/分片头/序号/时间戳/字节数；另有立体声上混、TEARDOWN 释放端口、以及「手机要 AAC
而这台机器没有编码器时会话照旧」四例。**这类测试以前没有，正是「只能上车才知道」的根源。**

## 七、上车验收清单（一次做完）

前提：`声音 › 麦克风` 打开（会弹录音授权），**改完要断开重连一次**（该项在连接建立时读入）。

1. **不上车也能做**：设置 › 诊断 › 麦克风自检。结论是「麦克风正常」再往下走；
   若是「没有声音」，先看车机设置里有没有别的应用占着麦克风、或车机的「语音助手」是否常驻录音。
2. 连上手机，喊一次语音助手，按日志顺序看四行：
   - `DMSDP microphone service announced: PCM 16 kHz mono uplink` —— 声明出去了；
   - `microphone: the phone wants the microphone (session N, SampleRate=…;ChannelNum=…;Codec=…)` ——
     **这一行记着手机真实要的格式**，以后所有判断都从它出发；
   - `microphone: uplink port N open at 16 kHz mono PCM ... waiting for the phone to connect`；
   - `microphone: the phone connected to uplink port N` → `microphone: capturing 16 kHz mono PCM from VOICE_COMMUNICATION`。
3. 说一句话，看 `microphone: 500 packet(s), 10000 ms of sound, peak N/32767, source …`：
   - `peak` 明显大于 0 → 声音真的在往手机送；
   - `peak` 一直是 0 → 车机麦克风被静音（自检里也会是「没有声音」）；
   - 出现 `judged slow-capture` / `silent-capture` → 日志会写换了哪个音源，看换完之后是否 `capturing … from VOICE_RECOGNITION`。
4. 如果手机仍然提示失败：
   - 日志里**没有** `the phone wants the microphone` → 手机没发起，问题在声明（`withMicrophone` 或权限），
     会话开始时会有 `microphone: switched on, but RECORD_AUDIO is not granted` /
     `microphone: switched off in settings` 之一；
   - 有 `the phone wants …` 但没有 `uplink port … open` → 手机没发 SETUP，把前面那条 `OPTIONS` 应答和
     `Simple`/`TCP` 头发我；
   - 有 `connected` 但手机没声音 → 把 `the phone wants …` 里的格式和 `capturing …` 的格式对一下，
     两者不一致就是协商没生效（这一版应该不会再有）。

## 八、仍然没验证的

- **没上车**：这一版的所有改动只在模拟器（音频全零）与 JVM 回环里验证过。
- **AAC 那条路没在真机跑过**：需要一台「无视 `2102`、坚持要 AAC」的手机。这台车上的手机要 PCM 的话，
  这条路径根本不会触发；触发时会打印 `microphone: encoding AAC-LC …`。
- **立体声是上混**：车机只采单声道，双声道请求把每个样本写两遍。手机侧听到的是双声道同源，
  对语音识别没有影响，但不是真立体声。
- **`VOICE_RECOGNITION` 的取舍**：它在语音识别上更好，但没有回声消除；如果车上出现「语音助手听到自己
  放的导航播报」，把 `HiCarAudioRecordSource.SOURCES` 的顺序改回 `VOICE_COMMUNICATION` 优先即可。

## 九、补测：电脑接上麦克风之后（同日，0.2.42）

模拟器之前没有可用输入，自检只能给出「没有声音」。接上电脑的麦克风后重跑，第一次拿到了**真实的通过**：

```
麦克风正常：峰值 71/32767，95% 实时，音源 VOICE_COMMUNICATION；AAC 编码可用（16 kHz，7 帧）
```

- **峰值 71** 是房间底噪（约 −53 dBFS），说话时会明显抬高；判定阈值是「峰值 > 0」，所以底噪不会误判成正常以外的结论。
- **95% 实时**：`AudioRecord` 的 20 ms 读取与挂钟基本对齐，说明模拟器这条通路没有额外缓冲。
- 第一次跑这条时 AAC 那句是「**编码器没有产出帧**」。查明不是编码器坏了，而是 **AAC 编码器要看到 end-of-stream 才吐帧**
  （它有一段前视缓冲）。于是给 `HiCarMicAacEncoder` 加了 `finish()`：送一个空的 EOS 输入，再取到编码器也报 EOS 为止
  （最多 64 步，避免收尾卡住）。25 个 20 ms 块 = 500 ms，正常应出 7 帧（每帧 1024 样本 = 64 ms），实测正是 7 帧。
- 这条顺带修掉了一个真实会话里的丢帧：采集结束时（手机挂断/切换）现在会先刷写再关编码器，
  否则最后一个字可能还留在 MediaCodec 里——**「说完最后一个字助手没反应」很可能就是这个**。

复现方式：设置 › 诊断 › 麦克风自检。要验证「说话能上去」，按着按钮说一句话即可，峰值应远高于底噪。

## 十、复查（同日，交付前）

按「别再让我上车调」这个标准把代码又过了一遍，补了三处：

1. **`SET_PARAMETER` 在 `SETUP` 之前到达时被丢掉了。** 原来的顺序是「先判这是不是当前会话，再处理设参」，
   而手机确实会在触发之后、SETUP 之前改一次格式（也可能给一个还没打开的会话设参）。这类消息被当成
   「不是当前会话」只记一行日志，后果是**之后仍按旧格式发**——正好是这一轮要消灭的那类不一致。
   现在设参在「会话是否打开」这道门之前处理：**一律回 200**（不让手机等），属于当前会话才真的换格式。
2. **诊断页显示会话中麦克风的实时状态**（`HiCarController.microphoneStatus()`）：待命 / 正在采集（含格式）/
   为什么停下。会话里打开设置就能看见，不用去翻日志。原来的 `status` 字段只写不读，等于死代码。
3. **自检前会提示占用**：如果当前会话正在采集，先记一行「这会测到争用而不是硬件」，再跑。

同时删掉两处死代码：`HiCarMicrophoneControl` 里 UDP 时代留下的 `remote`（只赋值不读），
以及上面那条从未被读过的状态字段（改成真被界面读）。

复查结论：改动只落在 `hicar/HiCarMic*`、`HiCarMicrophone*`、`HiCarController` 的装配与状态、
诊断页与文案、版本号与文档；**没有碰音频下行、视频、按键、网络、热点**这几条已经实车验证过的路径。

## 十一、上车验证：通过（2026-12-04，0.2.42 / 61）

日志 `hicar-log-20261204-221252.txt`（553 行，22:08:13 起，22:12:41 停，22:12:42 由数据线唤醒重启）。
车:BYD 宋Plus（QUALCOMM trinket、Android 10 / SDK 29、机型码 `00040A04`、蓝牙名 `宋Plus`），
已配对 `anye的HONOR V30 PRO`、`anye的Mate 80 Pro Max`。这一轮**只走有线**（`wireless off for this run`）。

### 1. 链路：有线 CDC-NCM 全通

`vid=0x12d1 pid=0x107e` → NCM 布局（class 2/13 + 10/0/1）→ `VPN: tunnel at 192.168.66.175/24` →
`DMSDP: listening on 192.168.66.175 ports 4006, 4007`，手机 `192.168.66.58` 拨进来。
HiChain 用屏幕上的六位码 `219996` 协商出 16 字节会话密钥，`HiCar handshake … version=15.2.0.255`。
`DMSDP service request: mask 0x31f wants display speaker microphone`，三个服务都宣布出去了。

### 2. 画面与下行声音

| 项目 | 日志里的证据 |
| --- | --- |
| 视频 | `7200 H.264 access unit(s), 0 dropped`；`decoder output 1920×944`（手机给 944，我们报 942，按实际画面走） |
| 下行音频 | `phone declares 48000 Hz, 2 channel(s), codec 0` → AAC；`4500 datagram(s) … 0 lost, 0 duplicate` |
| 分路 | `2 stream(s) [1008,1512]` — 导航 1008 与音乐 1512 同时出声，**分路在车上再次成立** |

### 3. 麦克风：9 次会话，2 次真的送了 10 秒人声

```
microphone: the phone wants the microphone (session 1205155518, no format); answering …
microphone: uplink port 38537 open at 16000 Hz mono 16-bit PCM, waiting for the phone to connect
microphone: the phone connected to uplink port 38537
microphone: capturing 16000 Hz mono 16-bit PCM from VOICE_COMMUNICATION
microphone: 500 packet(s), 10000 ms of sound, peak 16254/32767
```

| 观察 | 数值 | 含义 |
| --- | --- | --- |
| 会话数 | 9（`wants` / `open` / `connected` 各 9 次） | 每次喊语音助手都完整走完触发→SETUP→连入 |
| 送满 10 秒的 | 2 次，峰值 **22250** 与 **16254** | **人声确实上去了**，增益正常（底噪那几次只有 4–191） |
| 只发了 1 块就结束 | 6 次，峰值 4–191 | 手机开了流又立刻关，是它在探活/唤醒词，不是故障 |
| 首次会话 | 连上后 `capture ended (Socket closed); the picture continues`，**画面照常** | 0.2.40 那条「麦克风失败不杀会话」在车上成立 |
| 格式协商 | 手机 **没带 `ParaAudio`**（`no format`），随后 `SET_PARAMETER` 重申同一格式 | 实际跑的就是我们声明的 16 kHz 单声道 PCM；AAC 分支这条手机不触发 |

自检（车上、不接手机）：

```
microphone self-test: 麦克风正常：峰值 30813/32767，92% 实时，音源 VOICE_COMMUNICATION；AAC 编码可用（16 kHz，8 帧）
```

- **车机麦克风增益正常**（30813 是满量程的 94%），比桌面麦克风的底噪 71 高两个数量级。
- **这台 ROM 有 AAC 编码器**（8 帧 = 512 ms，与 500 ms 的输入吻合）。0.2.41 里那条「永远没被真机触发」的
  AAC 分支，至少在这台车上是能用的——只是这条手机的 DMSDP 用不到它。

### 4. 首次会话为什么会被关掉：手机连了两次 SETUP

日志顺序：`open 43417` → `connected 43417` → 新的触发（session 1205081861）→ `open 40069`。
`open()` 会先 `retire()` 上一代监听与连接，所以第一条连接以 `Socket closed` 收尾，手机用新会话重来一次，
之后 8 次都是单次成功。**这不是缺陷，是设计里的那一代切换**；只是日志里看着像「第一次失败」。

`RESETUP * DMSDP/1.0` 就出现在这次关闭之后，我们没回（见下）。

### 5. 本轮只改了两处日志，不改行为

1. **心跳行的首词**：`HiCar waiting for the phone: 120s, connections=2 …` 在已连接、7200 帧正在渲染时打印了
   四分钟——读日志的人会以为没人连上。现在按 `connections` 决定：未连接仍是 `waiting for the phone`，
   已连接改成 `HiCar session up`。
2. **`RESETUP` 的措辞**：原来写 `is not implemented; left unanswered`，像是漏做。OpenHC（在这台车上跑通过）
   同样不处理它（它自己的单测把 RESETUP 断言成 `UnhandledControlMessage`），而车上证据是：手机在
   RESETUP 之后两行就发了新的触发，流照常起来。所以改成
   `is outside the profile and left unanswered (the phone starts a new session when it wants the stream)`，
   并写明**不编造应答**的理由——乱回一个 200 才可能把本来能用的握手弄坏。

### 6. 仍未验证

- **无线（BLE 0xFDEE）**：这一轮 `wireless off`，蓝牙那半条仍是待办（`docs/HICAR_RECON.md` 的 RPA 结论没变）。
- **AAC 上行**：车机与模拟器都有编码器，但这台手机不要求 AAC，所以端到端没跑过。
- **立体声上行**：同上，手机只要单声道，上混分支未触发。
- **打电话**：仍走蓝牙 HFP，与 DMSDP 无关（见对话记录里的四条判定）。
