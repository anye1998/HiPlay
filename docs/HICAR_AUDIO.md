# 声音：分流、通道与「为什么不分声道」

手机把声音送进本接收端，靠的是 DMSDP 的**扬声器服务**（`speaker1`，服务类型 4）。这条路上有两件
互不相干的事，混在一起会得出错误结论：

1. **能不能放出声音** —— 服务声明 → 手机触发数据会话 → 车机回 `SETUP` → 手机往我们的 UDP 口推加密
   的 AAC。任一步没走通，车里就一点声音都没有。
2. **音乐和导航是不是分开的** —— 只有在服务声明里**明确告诉手机「这车能分两路」**之后，手机才会把
   导航播报从音乐里拆出来，并用 SSRC 的高 16 位写用途、低 16 位写总线号。我们这边再按
   `HiCarAudioBus` 把它们派到不同的 lane（`HiCarAudioSink`），各走各的通道。

第二件没做到时，第一件可能完全正常：声音有，但音乐和导航混在一条流里，车机再怎么调也分不开。

## 2026-11-28 的实测：为什么「没有分声道」

### 声明的形状错了

原来 2102 里写的是：

```json
{"profiles":[],"extendInfo":{"1000":"true","1001":"8:4096:1","1002":"1.0"}}
```

`1000/1001/1002` 来自华为的那份分流策略说明（能力 / 策略 / 策略版本），看着像是对的，但这台手机
不解析这几个数字键。参考项目（OpenHC，同一台手机上验证过）发的是**两个具名键**，而且顺序、附带字段
都不能少：

```json
{"codecs":[],"currentVolume":{"a":false},
 "extendInfo":{"MultiAudioBusCap":"true","MultiAudioBusPolicy":"8:4096:1"},
 "profiles":[],"soundEffect":0}
```

- `codecs`/`profiles` 空数组 = 「用默认的 AAC」；
- `MultiAudioBusCap` / `MultiAudioBusPolicy` 是字符串，不是布尔、不是数字；
- `8:4096:1` 是实测能分流的策略串，改了手机就不再按这个方式分；
- `currentVolume` / `soundEffect` 含义未确认，原样照发——键集合本身就是线上格式的一部分。

同时把 `2003/2004/2005` 改成**空串**（参考项目如此）。原来我们发 `48000,44100` / `1` / `12`，这些
手机并不读，2102 之外的格式声明只可能被误读。

### SETUP 里的编码号也错了

`SETUP` 的 `Codec` 头原来写 `0`（PCM），而我们在 2102 里声明、并且实际解码的是 **AAC**（`Codec` 1）。
参考项目的注释说手机最终选哪种编码看 2102、`Codec` 不影响它，但头与实际不一致没有任何好处，已改为 `1`；
UDP 传输不再写 `TCP: 0`（参考项目只在选 TCP 时才带这个头）。

## 怎么看下一份日志

心跳行现在带音频状态，三种取值对应三件完全不同的事：

```
HiCar waiting for the phone: 30s, connections=2, …, audio=off
HiCar waiting for the phone: 30s, connections=2, …, audio=offered
HiCar waiting for the phone: 30s, connections=2, …, audio=playing
```

| 值 | 含义 | 下一步看什么 |
| --- | --- | --- |
| `off` | 这台设备上音频管线没建起来（无 AAC 解码器 / UDP 口开不出来） | 前面的 `audio: no AAC decoder` / `UDP receiver could not open` |
| `offered` | 服务已声明，**手机没有来触发** | 手机可能把声音走了蓝牙 A2DP；此时车里听到的是**一条混流**，与分声道无关 |
| `playing` | 已协商出 UDP 端口，手机在推流 | 分不分声道看 `audio:` 行里各 lane 是否都出现 |

分流成功后，日志里应当同时出现 `media` 和 `navigation` 两条 lane 的启动行，以及
`nav focus: taken/released` 的切换记录。

**验证情况**：2102 的形状、`2003/2004/2005` 为空、`Codec 1` 都有单测（`HiCarServiceAnnounceTest`）；
实车效果尚未验证——0.2.24 是第一次带这套声明上车。

## 2026-11-28 23:12 的实测：手机确实在推流，我们把它全丢了

这一版日志同时给了两个关键事实。

**一、音频会话这次真的起来了**（上一版没有）：

```
speaker: SETUP sent (AAC over UDP, encrypted, RTCP off); no audio yet
audio: UDP stream expected from 192.168.66.31:51396
speaker: UDP transport negotiated
speaker: phone audio is AAC 48000 Hz, 2 channel(s)
nav focus: guidance is talking (com.amap.hmapp); the speaker follows
```

也就是说：2102 改成具名键之后，手机认了扬声器服务、开了会话、报了远端端口，导航播报的
焦点消息也来了。**分流声明这一段是通的。**

**二、每个数据报都被我们自己的解析器扔掉**：

```
audio: datagram rejected (audio ADTS header); contents not logged   ×3
```

数据报到达、`0xAB` 记录头正确、AES-CTR 解密成功、RTP 头（PT 96、SSRC 带总线号）也解析成功，
最后一步——`adts()` 要求载荷以 ADTS 同步字 `0xFF 0xF?` 开头——不成立，于是整包作废。三条之后
日志不再重复，之后就是彻底的安静。

原因：这个接收端的音频解析是照**第一台手机**写的，那台发 ADTS；这台手机（HarmonyOS NEXT）发的是
**不带 ADTS 头的 AAC 访问单元**——采样率、声道数只在 `SET_PARAMETER` 里声明过，流里没有。参考项目
的做法正是「以 ADTS 开头就当 AAC，否则按另一种分帧处理」，它从没假设 ADTS 一定存在。

### 现在的解析

`HiCarAudioMedia.payloadFrames` 先看载荷开头：

- `0xFF 0xF?` → ADTS 路径（原样保留，其他机型仍走这条）；
- 否则 → 一条访问单元：若开头是 `RFC 3640` 的 `AAC-hbr` 头（两字节「AU-headers-length」=16 位，
  后两字节里 13 位是 AU 长度），长度与载荷自洽就把这 4 字节剥掉，否则整段当一条；
  采样率/声道取 `SET_PARAMETER` 声明值（`declaredSampleRate` / `declaredChannels`），
  解码器本来就用这两个值构造 `csd-0`，所以裸 AAC 可以直接解。

前 3 个「不是 ADTS」的载荷会把**前 12 个字节按十六进制打进日志**（只打 3 次），
下一次不用再猜它到底是裸 AAC、带 AU 头，还是别的东西。

单测：`a payload without an adts header is played as one access unit`、
`an rfc3640 au header is stripped before the access unit`，ADTS 路径的旧用例全部保留。

## 2026-11-29：按参考项目 0.3.0 重做载荷识别（这才是「没声音」的真因）

上一节把 `audio: datagram rejected (audio ADTS header)` 解释成「裸 AAC」，那仍然是从一行业务日志倒推的结论。
把参考项目 **0.3.0**（`GGBondLab/OpenHC`，本机验证过的版本）整段读完后，真正的做法是这样的：

> `AudioDepacketizer` 的注释第一句：**载荷的实际编码按载荷本身判断（以 ADTS 头开头就是 AAC，否则当 PCM），
> 不看车机要的是什么。**

也就是说，这个接收端原来「一律 ADTS、否则作废」的前提，在协议里根本不存在。参考项目支持的是三种形状：

| 形状 | 判据 | 处理 |
| --- | --- | --- |
| ADTS 帧 | 同步字 `0xFF 0xF?`、layer 00、采样率索引 ≤12、帧长装得下 | 去头，交 AAC 访问单元 |
| 12 字节前缀 + ADTS | 前缀第 0 字节 0、第 1 字节 1..3，第 10～11 字节（大端）等于 ADTS 帧长 | 去前缀，再按 ADTS |
| 16 位 PCM（常带同一前缀，可能带 4 字节包尾路号） | 相邻采样差的平均绝对值 < 13000（两种字节序里取小的） | 直接写 `AudioTrack` |

外加一个关键事实：**`ParaAudio` 里手机报的是 `Codec=0`，按 SETUP 里的编号就是 PCM**。我们原来那行
`speaker: phone audio is AAC …` 是把手机自己的声明改写成我们想听的答案，日志因此一直在骗人。

### 现在这一版（`HiCarAudioPayload.kt`，纯逻辑，有单测）

- `HiCarPayloadHeader`：12 字节前缀（声明长度必须装得下、且最多多 16 字节）、包尾 4 字节路号（第 2 字节 1、
  第 3 字节非 0 时有效）。包尾路号优先于 SSRC —— 分流时 SSRC 低 12 位会逐包变化，包尾才是稳定的路号。
- `HiCarAdtsHeader`：ADTS 粗判，与参考项目的判据一致。
- `HiCarPcmProbe`：相邻采样平均绝对差判「像不像声音」，两种字节序取小者；样本不足 64 个差值时不下结论。
- `HiCarPcmByteOrder`：逐包累计两种字节序的差值，攒够 4096 个差值且一侧不到另一侧一半才定；静音一直不定
  （按小端放），免得把本来正常的流换坏。
- 判定结果**记在流上**，只在变化时打一行：`audio: payload is PCM — 16-bit PCM behind the 12-byte prefix; 48000 Hz, 2 channel(s)`。

播放端：`HiCarAudioSink` 的每条 lane 现在两种都能放 —— AAC 走 `MediaCodec`，PCM 直接进 `AudioTrack`
（16 位、按声明采样率/声道），大端的在写入前交换字节；增益与限幅对两者都生效。

### 另外两处握手对齐

- **先回 200，再发 SETUP**。参考项目的顺序是：手机 `SET_PARAMETER`（`msdp_trigger_method: OPTIONS`）→
  车机回 200（带手机自己的 CSeq）→ 车机用自己的计数器发 SETUP。我们原来直接发 SETUP。
- **SETUP 头顺序**按参考项目：`ServiceID, ServiceType: 3, DataSessionID, CSeq, Simple, CryptoVer,
  CryptoAbility, CryptoAlg, Fillp, Codec, Transport`；UDP 不写 `TCP` 头，`Transport` 里的
  `client_port=<port>--1` 保持（第二个口写 -1 表示不建 RTCP，手机建发送端前会检查它小于 0）。
- **`ParaAudio` 改成按 `名=值` 解析**，不再用一条固定顺序的正则；值读不懂时只记日志、不下结论，
  免得一行格式差异把整条音频会话掐掉。

### 下一份日志要看的

```
speaker: phone declares 48000 Hz, 2 channel(s), codec 0; ParaAudio=SampleRate=48000;Format=16;ChannelNum=2;Codec=0
audio: payload is PCM — 16-bit PCM behind the 12-byte prefix; 48000 Hz, 2 channel(s)
audio: media lane started, PCM 48000 Hz, 2 channel(s), …
audio: 1 PCM block(s) on media …            ← 声音应当在放了
```

若出现 `audio: payload is AAC (was PCM)` 或反复变化，说明判定被抖动影响，那条日志会带上是哪几个字节造成的。

**仍未验证**：这台手机到底发 PCM 还是 AAC、12 字节前缀是否真的存在。这三行会在下一次上车时直接给出答案，
不需要再猜。

## 2026-11-29：导航和音乐为什么曾经分得开，又在移植 OpenHC 后分不开了

这是两个不同的问题，之前被我混成一个：

| | 现象 | 根因 |
| --- | --- | --- |
| A | 23:12 起**完全没声音** | 2102 改成手机会认的具名键后分流真开了、打包形状变了，而解析器还是 ADTS-only（已在 0.2.26 覆盖三种形状） |
| B | **导航与音乐分不开** | 移植 OpenHC 时把「播报期间把音轨切到导航声道」换成了「只压低音乐」 |

### B 的证据链

- `affdda7`（OpenHC 移植）**之前**的 `HiCarAudioSink` 有 `setStreamType(type)`，注释写着
  “Asks for a different output route, e.g. the navigation channel while guidance is talking”；
  控制器里是 `sink.setStreamType(if (active) navigationStreamType else 0)`，默认值
  `DEFAULT_NAV_STREAM = 14`（本机导航声道）。
- `docs/HICAR_MIGRATION.md` 7.55 记录过那次实车：**「播报期间声音走的是导航流，释放后回到媒体流」**，
  「14 确实生效了」，但「功放/HAL 把两路流都送到同一个物理输出」——所以分的是**音量与通道**，不是左右喇叭。
- `affdda7` 之后，`setStreamType` 没了，`routeNavigation()` 只剩 `sink.setNavigationFocus(active)`，
  而这句只做 `holdDuck()`：把音乐压到 0.32，**音轨仍留在媒体声道**。
  于是导航播报用音乐的音量、和音乐混在一起——正是「分不开」。
- 同一时期 `git log -S setStreamType` 只有 `affdda7` 一次变动，没有别处补回来。

### 现在的规则（`HiCarAudioSettings.streamForMedia`）

- 手机**真的分出**导航流（存在 `NAVIGATION` lane）→ 音乐不动，播报走导航 lane；
- 手机**把播报混进音乐**（这台手机就是这样，17:55 的日志只有一路 `1003`）→ 播报期间把**音乐 lane 切到导航声道**
  （本机 14），播报结束切回媒体声道；切换在播放线程上、下一个缓冲生效，不会与写入竞争（与旧实现同一做法）；
- 两种情况都保留压低音乐，因为混流时压低才是让播报听得清的手段。

日志：`audio: guidance is talking and the phone mixes it into the music; the music lane moves to 声道 14 until it stops`，
结束时 `audio: guidance stopped; the music lane is back on 声道 3`；真正切换时另有 `audio: media lane moved to 声道 14`。

单测：`guidance moves the music lane only when the phone mixes it in`、`a lane left on automatic stays automatic through a prompt`。

**仍未验证**：这台车机 14 号声道的实际音量曲线是否与自带导航一致（11-20 那次是生效的，但那次是单音轨、无 lane 结构）。

### 上车前已经验过的部分（0.2.27 之后，`HiCarAudioChannelSwitchTest`）

不靠日志推断，用 Robolectric 直接驱动播放线程：

1. **媒体 lane 起在媒体声道**（`lane started, PCM … 声道 3`）；
2. **播报开始 → 重建到导航声道**（`lane moved to 声道 14`），而且**没有** `channel 14 is not usable` 那一行
   —— 说明 14 号声道是被旧构造器真正建成，不是被 ROM 拒绝后退回用途路由；
3. **播报结束 → 回到媒体声道**（`lane moved to 声道 3`）；
4. **手机真分路时不动音乐**（存在 navigation lane → 断言没有任何 `lane moved`）；
5. **PCM 整条播放路径真的跑完一次**（帧 → 音轨 → 写入 → `PCM block(s)` 日志），不再只是"代码看起来对"。

Robolectric 没有声卡，所以"好不好听"验不了；验的是**建在哪个声道、走没走到写入**，也就是这次出问题的那两处。

### 仍然只有上车能验的两件

1. 这台手机当前发的是裸 ADTS、前缀+ADTS，还是 PCM —— 日志的 `payload is …` 会直接说；
2. 14 号声道在这台车机上的实际音量曲线是否与自带导航一致（11-20 生效过一次，但那时是单音轨结构）。

断音风险：播报开始/结束时重建音轨会有几十毫秒空档，旧实现也是这么做的；如果实测发现切掉了开头的字，
改成「播报期间提前 200 ms 切换」或「两条音轨交替」都可以，但那要实车听感来定。

## 重构不得丢失的行为（这次丢的就是这一条）

`sink` 在 `affdda7` 被整块重写成「按用途分 lane」时，`setStreamType` 没有被搬过去，也没有任何东西会因此报错——
代码照样编译、日志照样好看，只是车里不再分开。**这类丢失只有两种东西能拦住：一条断言执行的测试，和一张清单。**

| 行为 | 谁在守 | 丢了会怎样 |
| --- | --- | --- |
| 播报期间音乐 lane 切到导航声道，结束切回 | `HiCarAudioChannelSwitchTest`（断言 `lane moved to 声道 14` / `声道 3`）、`HiCarAudioLaneTest`（`streamForMedia`） | 播报用音乐音量、混在音乐里，声音"分不开" |
| 手机真分路时不动音乐 | `HiCarAudioChannelSwitchTest` 第二例 | 音乐被搬到导航声道，音乐音量失效 |
| 导航声道被 ROM 拒绝时明确说出来 | `makeTrack` 的 `channel N is not usable` 行 + 测试断言它**不出现** | 静默退回用途路由，日志仍写 `声道 14`，看着对、听着错 |
| 压低音乐（duck）在混流时仍保留 | `setNavigationFocus` 的 `holdDuck` | 播报被音乐盖住 |
| 声音走哪条通道由设置决定，改动下次生效 | `HiCarAudioSettingsStore` | 设置页变成摆设 |

这张表的意义：下次再动 `sink`，逐条对一遍即可，不必靠上车才发现少了一条。新增行为也请往这张表里加一行。

## 2026-11-29 19:14 的实测：手机**确实分了两路**，是我们把两路都当成音乐

这份日志第一次证明分流在真车上成立，也第一次看清我们错在哪：

```
speaker: phone declares 48000 Hz, 2 channel(s), codec 0; ParaAudio=…
audio: a payload tail names bus 8, which is outside the documented range; using the SSRC
audio: payload is AAC — an ADTS frame behind the 12-byte prefix
audio: media lane started, AAC 48000 Hz, 2 channel(s), 自动
audio: guidance is talking …; the music lane moves to 声道 14
audio: media lane moved to 声道 14
audio: 400 PCM block(s) on media; frames by stream: 8=409, 4096=46     ← 两路，全在 media
```

**两路是真的**：`8` 和 `4096` 是两个不同的流，导航播报开始后 `4096` 才出现。三处错误让它们都落到 media：

### 1. 包尾是「路号」，不是「路号减 1000 的值」

参考 `AudioBus.lane` 的写法是 `(1000 + 包尾) & 0xFFF`。手机写的是策略串里的**完整路号**：
分流那一路是 **4096**，而 SSRC 里同一路已经回绕成 1000。所以

```
(1000 + 8)    & 0xFFF = 1008  → 第 8 路（音乐）
(1000 + 4096) & 0xFFF = 1000  → 第 0 路（导航）
```

我原来直接把包尾当路号用：8 和 4096 都不在 1000..1063，于是「未知路号」，退回按 SSRC 判断，
两路都被判成设备默认 → media。日志里那句 `a payload tail names bus 8, which is outside the documented
range; using the SSRC` 就是我自己写下的错误证据。

### 2. 缺了分流的**状态机**，只有一个「每包现算」的映射

参考的 `AudioRouter` 把「手机是否分流」当成会话级状态，进入条件（任一即成立）：

- 分流焦点消息（设备 module 4，type 14 / 16）；
- 带非空 `multiPolicy` 的策略消息（type 15）；
- 第 8 路上出现包。

进入之后：第 8 路 = 媒体；第 0 路 → 最近一条「要焦点」的分流消息所指的用途（默认导航）；其他路 = 媒体。
**没进入之前一律当媒体**——因为手机不分流时导航就混在音乐那一路里。

我原来只有 `HiCarAudioRoute.of(usage, bus)`，逐包算，两种情况分不开，于是导航要么被判成 media，
要么（在旧版）整条流被搬去导航声道、把音乐也带走了。

### 3. 带包尾的包，前缀里那个长度字段不作数

`trailerBus` 的注释写明：带包尾时，去掉 12 字节头和 4 字节包尾，中间全是数据，头里声明的长度不适用。
所以 ADTS 要从「前缀之后、包尾之前」这一段去找。我原来先按声明长度去比，找不到 ADTS 就落进
「裸 AAC」分支——声音能出来纯属侥幸（ADTS 头被当成裸帧的一部分丢掉，解码器靠 csd-0 硬解）。

### 现在的行为

- `HiCarAudioBus.laneOf(ssrc, trailer)`：包尾按 `(1000+尾)&0xFFF` 归约；
- `HiCarAudioRouter`：分流状态机，规则与参考一致，13 个单测覆盖（含「分流前第 0 路仍是音乐」）；
- 一旦判定分流，媒体 lane **不再**为播报切到导航声道（播报有自己的 lane），切了反而会让音乐跳一下；
- 日志：`a packet arrived on bus 8, so the phone splits its audio …`、`bus 0 now goes to navigation`，
  以及 `navigation lane started, AAC 48000 Hz, 2 channel(s), 声道 14`。

**下一次日志该看到**：`frames by stream: 1008=…, 1000=…`（两路分开计），且
`navigation lane started … 声道 14` 与 `media lane started … 声道 3` 并存。

## 2026-11-29 19:52 的实测：车上确认分开（0.2.29 / 48）

车主确认「导航与音乐分开出声」。日志（`hicar-log-20261129-195255.txt`）里能对上的证据，按时间顺序：

| 行 | 内容 | 说明 |
|---|---|---|
| 3 | `app: com.anye1998.hiplay 0.2.29-debug (48)` | 版本号第一次能和代码对上 |
| 187 | `phone audio focus: type 2; wants focus; usage 13 (voice)` | 模块 4 的老式焦点消息按用途解析出来了（原来是 `ignored`） |
| 195 | `payload is AAC — an ADTS frame behind the 12-byte prefix, in front of the 512 lane tail` | 第一条流是路号 512，走 media（路号不在 0～63，按媒体处理） |
| 199 | `media lane started, AAC 48000 Hz, 2 channel(s), 自动` | 音乐在自动（按用途），不是被钉在导航声道 |
| 208–209 | `the music lane moves to 声道 14` + `media lane moved to 声道 14` | 播报先到（`module 1 type 503`），分流消息还没到，走了混合时的兜底 |
| 211–212 | `phone audio focus: type 14, split; wants focus; usage 12 (navigation)` + `the phone splits its audio …` | 分流证据到手，状态机进入分流 |
| 214 | `media lane moved to 自动` | 音乐退回自动，不再占导航声道 |
| 215 | `navigation lane started, AAC 48000 Hz, 2 channel(s), 声道 14` | 导航有了自己的音轨和自己的声道 |
| 254–255 | `800 PCM block(s) on media` / `800 PCM block(s) on navigation` | 两条 lane 同时出声，各自在写 |
| 237 | `3 stream(s) [1000,1008,1512]` | 手机真的在推三路（导航 1000、音乐 1008、语音/提示 1512），0 lost 0 duplicate |

### 留下的一个小动作（不影响分开，只是会「跳一下」）

第一次播报时，`module 1 type 503` 比 `module 4 type 14` 早到几十毫秒，于是音乐先被兜底规则搬到 声道 14，
紧接着分流证据到达又搬回 自动（208→214）。`splitting` 是会话内锁存的，所以**一次会话只会发生一次**，
之后每次播报都直接在各自的 lane 上。这条兜底规则本身不能删：不分流的手机要靠它才能让播报跟上导航音量。
真要去掉这次跳动，只能给「搬音乐」加一个几百毫秒的宽限期、期间收到分流证据就取消——代价是不分流的手机上
播报的第一个字仍留在媒体声道。在拿到「不分流手机」的实测样本之前不动它。


## 2026-12-04：语音助手一喊，麦克风失败，HiCar 直接退出

用户报的现象：在车上喊语音助手 → 手机提示"麦克风调用失败" → HiCar 自己退出。

### 结论：麦克风这条路是按**另一份参考**写的，和这台车上的手机对不上

原来的实现（注释写着 ported from huducat586/hicar-android-receiver）把上行当成"车机往手机的
`client_port` 推加密 UDP 数据报"，并且用一个四步状态机（`OPTIONS → cryptoswitch → SETUP → PLAY`）
要求手机照这个顺序来。这台车上的手机走的是 OpenHC 那条路（OpenHC 在车上跑通过有线），两者在四处不一样：

| 环节 | OpenHC（车上验证过） | 原来的实现 | 后果 |
| --- | --- | --- | --- |
| 触发应答 | 先回 `200 OK`，再发车机自己的 `OPTIONS` | **不回声 200**，直接发 `OPTIONS` | 手机等 200，协商走不下去 |
| 能力协商 | `TCP: 1`、`Fillp: 0`、`Codec: 0`（PCM）、`Simple: 1` | `TCP: 0`、`Codec: 0`、`Simple: 0` | 手机按 UDP 准备收端 |
| 谁连谁 | SETUP 后车机开 **TCP 监听**，手机连进来，车机往这条连接写 | 车机开 **UDP socket**，往手机 `client_port` 发 | 手机去连 `server_port`，那儿根本没人在听 |
| 设参 | 只回 200，参数照办 | 只认 `SampleRate=48000;ChannelNum=2;Codec=0` 的**整串相等** | 手机发 16000/1/1，落到 `else` **抛异常** |

第四行是"HiCar 退出"的直接原因：`HiCarMicrophoneControl.receive` 抛出的 `HiCarWireException`
会一路穿到 `serveStreams`，那里把它当成致命协议错误，`session?.close()` 随之执行——麦克风开不了，
连带把画面和整条会话关掉。**麦克风失败绝不该杀会话。**

### 改法（全部照 OpenHC）

- `HiCarMicrophone`：不再有 UDP socket。`open()` 用 `ServerSocket(0, 1, ownerAddress)` 绑一个临时端口
  （绑不上具体地址时退到通配），accept 后把加密帧写进这条 TCP 连接；手机连上即开始采集。
- 采集改成 **16 kHz 单声道 16 位 PCM**（20 ms 一块，640 字节），音源优先 `VOICE_COMMUNICATION`、
  退 `MIC`，系统有回声消除/降噪就打开。**不再用 AAC 编码器**——省掉车机上最容易缺的那一环。
- 打包用 `HiCarMicPacketizer`：RTP（PT 0、SSRC 0x44C、90 kHz 时间戳）+ 12 字节分片头 + PCM，
  最后一片置 marker；外壳仍是 `0xAB ‖ 长度 ‖ IV ‖ AES-CTR`，与下行同一种记录格式。
- 服务声明改成 OpenHC 的形状：`2005/2004/2003` 三个空串 + `2102` 能力 JSON
  （`codecs:[1]` 只给 PCM、16 kHz、`channel:16` 单声道、`format:1`）。原来的 `2003=48000/2004=1/2005=12`
  在协议里没有对应含义，手机不会据此协商出我们能发的格式。
- `HiCarMicrophoneControl` 重写成**宽容**版本：不认识的请求记一行日志、不回、**不抛**；
  触发→200+OPTIONS（TCP:1/Simple:1）、SETUP→开监听并回 `server_port`、PLAY 只回 200、
  TEARDOWN/CLOSE→回 200 并释放端口。`mic1` 这条路上已经没有 `HiCarWireException` 了。

### 验证到哪一步

- `HiCarMicrophoneControlTest` 7 例：触发应答顺序与 OPTIONS 字段、SETUP 回的 `server_port`、
  重复 SETUP 复用端口、7 种"以前会抛异常"的畸形消息都不抛、麦克风关闭时回 403、
  TEARDOWN 释放端口、PLAY 只回 200。
- **没上车验证**：模拟器没有蓝牙、也没有麦克风路由，端到端只能到车上试。车上要看的日志行：
  `DMSDP microphone service announced: PCM 16 kHz mono uplink`、
  `microphone: uplink port N open, waiting for the phone to connect`、
  `microphone: the phone connected to uplink port N`、
  `microphone: 500 packet(s), ... ms of sound sent`。
  如果卡在第一步（没有 announce），说明 `withMicrophone` 或录音权限没开；
  卡在第二步（没有 port open），说明手机没发 SETUP，看它前面的 OPTIONS 应答与 `Simple` 头。

## 2026-12-04（0.2.41）：麦克风按手机要的格式采，采不到就换音源并说清楚

0.2.40 修的是「麦克风失败不要连带杀会话」；这一版修的是「为什么手机说失败」。

- **格式不再假设**：`ParaAudio` 里的 `SampleRate/Format/ChannelNum/Codec` 现在被解析并照办
  （`HiCarMicFormat`）。注意两个编号方向相反：手机的 `ParaAudio` 里 `Codec=1` 是 PCM、`0` 是 AAC；
  我们 `OPTIONS` 的 `Codec` 是压缩标志，PCM 写 0、AAC 写 1。原来固定发 16 kHz 单声道 PCM，
  手机若按自己的默认要 48 kHz 立体声 AAC，收到的就是一段它解不了的数据——外观上就是「麦克风调用失败」。
  要 AAC 时走 `HiCarMicAacEncoder`（MediaCodec AAC-LC）+ `HiCarMicAdts`，PT 96。
- **采集判定**（照 DiPlay 的 `MicrophoneCaptureCheck`）：开始 300 ms 不测，随后 1.5 s 记实时率与峰值，
  低于 50% 实时判 `slow-capture`、峰值全 0 判 `silent-capture`，判坏就换下一个音源重开：
  `VOICE_COMMUNICATION` → `VOICE_RECOGNITION` → `MIC`。每次判定连峰值写进日志。
- **自检按钮**：设置 › 诊断 › 麦克风自检，不接手机录两秒给结论（正常/没有声音/采集跟不上/打不开/没权限）。
- **回环测试**：`HiCarMicLoopbackTest` 用真 socket 演手机那一侧，触发→SETUP→连端口→读帧→解密→
  校验 RTP 与分片头，另含立体声上混、TEARDOWN、以及「要 AAC 但没有编码器时会话不挂」四例。

细节、fork 盘点与上车验收清单见 `docs/HICAR_MIC_RESEARCH.md`。

## 2026-12-04（0.2.42 实测）：麦克风在车上通了

`docs/HICAR_MIC_RESEARCH.md` 第十一节是完整证据。结论三句：

- 9 次语音助手会话全部走完「触发 → 200 + OPTIONS → SETUP → 手机连 TCP 端口」；其中 2 次送满
  10 秒人声（峰值 22250 / 16254），另外 6 次是手机探活、只发一块就关（峰值 4–191）。
- 首次会话的连接被手机关掉后，日志是 `capture ended (Socket closed); the picture continues` ——
  **画面与下行声音都没受影响**，0.2.40 立的那条规矩生效了。
- 车上自检：`峰值 30813/32767，92% 实时，音源 VOICE_COMMUNICATION；AAC 编码可用（16 kHz，8 帧）`。
  顺带确认这台 ROM 有 AAC 编码器；这台手机不要求 AAC，所以压缩上行仍未在真机跑过。

## 2026-12-05（开发时 0.2.48，发布为 1.0）：在软件里给音乐和导航各一个音量

**问题**：车机音量旋钮到**一档**，音乐和播报都还太响。旋钮是车机的、共用的、档位很粗，
1 档已经是最低；这台车能调的只剩「我们写进 `AudioTrack` 的采样」。

**做法**：`HiCarAudioSettings` 多两个字段，`mediaLevel` / `navigationLevel`，0–100%，
默认 100%。`levelDb(level) = 20·log10(level/100)`，只会 ≤ 0 dB（这一项只衰减，放大是随速音量的活）；
0% 记作 `MUTE_DB = -60`，而不是 `log10(0)` 的 -inf。

- **叠加顺序**：`HiCarAudioSink.gainFor()` = 车速增益 + 音量电平，一次 `HiCarPcmGain.applyPcm16`
  走完。所以 30% + 高速 +10 dB = 净 -0.5 dB，曲线仍在**这个基线之上**加，听感关系不乱；
  限幅器只在净增益为正时才介入。
- **立刻生效**：音量在写采样时取，拖动滑杆下一块就变（不用重连）；声道仍然要等下一支 track
  重建（拆 track 会断几百毫秒）。`HiCarAudioSink.updateSettings` 因此把两种改动分成两种说法写日志：
  `audio: levels music 35%, navigation 100% (music -9.1 dB, navigation +0.0 dB); applied from the next block on`。
- **试听跟着电平走**：`preview()` 对生成的音调也施加同一电平，否则「试听」答的不是「这样是否够轻」；
  0% 时日志会明说 `the music level is 0%, so its preview will be silent`。
- **通话/提示音不动**：这两个 lane 没有滑杆，电平固定 0 dB——通话音量有手机和车机自己的免提处理，
  提示音是手机有意给的短促音。
- **兼容**：老安装读不到键时取 100%，等于行为不变；这一点是刻意的，新功能不能悄悄把已有的车变小声。

**仍然只能上车验的两件**：① 35% 在真实功放上的听感（本机是数字电平，衰减是线性的，但功放和小喇叭的
响度曲线不是）；② 手机把播报混进音乐流时，播报跟音乐同一条，此时**「导航音量」不起作用**——
这台车的手机是分两路的（见 2026-11-29 19:52 一节），所以正常情况下两路各调各的。

设置页文字：「输出音量」在「声音」页第一屏，音乐/导航各一行，行内同时给百分比与 dB，滑杆按 5% 一档。

## 2026-12-08（1.0.1）：两个声音故障——第一声走错声道，和「过一会儿全没了」

同一次实车会话（无线，1920×942，6 分钟）里暴露了两个独立问题，日志都是现成的证据。

### 1. 一段时间后声音完全消失：一行日志把播线程打死了

```
audio: 7200 PCM block(s) on media (+4.7 dB); frames by stream: 1000=3396, 1008=6972, 1512=231
audio: media playback stopped (IllegalFormatConversionException)
```

之后每个心跳都还写着 `audio=playing`，包也一直进来（22500 个、0 丢），但 `decoded` 停在 7200 ——
**播放线程已经退出**，而且 `startWorker()` 看到 `worker != null` 就不再重开，所以整个会话再也没有声音。

原因是我在 0.2.48 加输出电平时把限幅日志拆成了两段字面量：

```kotlin
"audio: … gain %+.1f dB (speed %+.1f, level %+.1f), " +
    "limiter engaged on %d of %d samples".format(gain, speedDb, levelDb, limited, samples)
```

Kotlin 里 `.format` 只绑定**第二段**字符串，于是 `%d of %d` 先收到三个 `Double` ——
`IllegalFormatConversionException`。它只在「限幅器真的介入 + 正好是第 400 的整数倍那一块」时抛出，
所以开车前 3 分钟一切正常，之后才突然安静。

改法分三层：

1. **格式化不再手写**：`HiCarAudioText` 用带类型的参数拼每一条日志，`HiCarAudioTextTest` 把每条都格式化
   一遍，写错就是红测试，不是哑掉的车。
2. **一块失败不许终止 lane**：`run()` 改为逐块 try/catch，失败就丢掉解码器与 track、退避后重建，并记
   `audio: <lane> recovered from <reason> (n so far)`；前三次与每 20 次记一行。
3. **线程停了要能自己起来**：`startWorker()` 检查 `isAlive`，发现线程已死且还有帧进来就重开，并记
   `audio: <lane> play thread had stopped; started again because frames are still arriving`。

### 2. 第一声导航从音乐声道出来：分流通知晚到 5 ms

```
21:26:5x nav focus: guidance is talking (com.amap.hmapp); the speaker follows
21:26:5x audio: guidance is talking; the music lane moves to 声道 14 in 250 ms unless the phone splits…
21:26:5x phone audio focus: type 14, split; wants focus; usage 12 (navigation)
21:26:5x the phone splits its audio (split focus message): bus 8 is music, bus 0 is its own lane
```

「导航开始说话」这条比「手机把播报分到自己那一路」早到 5 ms。这 5 ms 里到达的 bus 0 包，旧规则按
「还没证明分流」当音乐处理，于是播报的第一个音节从音乐 track 出来；而音乐 track 当时又被上一条消息
推去声道 14、再被分流消息推回来 —— 一次 5 ms 内的「建 track → 拆 track」，把这一声也切了。

- **路由**：`HiCarAudioRouter` 多一个 `navigating` 状态，由「导航开始说话」这条帧设置。bus 0 的包在
  `splitting || navigating` 时直接走 `splitRoute`（导航），第一个包就是导航。
- **不再抢动音乐**：`streamForMedia()` 增加 `promptAgeMillis`，只有提示开始说话满
  `PROMPT_GRACE_MILLIS = 250 ms` 且仍没有分流证据，才把音乐 lane 挪到导航声道。真分流的手机永远不挪，
  真混音的手机在第一声之前就挪完了。

### 顺带：焦点有声了，duck 不再等于 pause

`requestFocus()` 的监听器原来什么都不记，而且把 `LOSS_TRANSIENT_CAN_DUCK` 也当成「失去焦点」→
音乐 lane 停写。车机自己的提示音、雷达声都会走到这条路上。现在：

- 每次焦点变化记一行（`audio: focus lost for now; the music lane pauses` / `…the system wants room…`）；
- `CAN_DUCK` 只是把音量降到 `SYSTEM_DUCK_LEVEL`（20%），`setWillPauseWhenDucked(false)` 让系统送这个
  回调而不是直接暂停；真正的 `LOSS` / `LOSS_TRANSIENT` 仍然暂停。

### 下一次上车要看什么

- 播报第一声是否从导航声道出来（日志里 `navigation lane started, … 声道 14` 应出现在第一条
  `guidance is talking` 之后、且没有 `media lane moved to 声道 14`）。
- 长会话里 `PCM block(s)` 的计数要一直长到会话结束；出现 `recovered from` 说明还有别的坏块，把那行
  发回来。
- 若某次静音，日志里应能直接读出原因：`focus … pauses`、`play thread had stopped`、或 `recovered from`。

## 2026-12-09（1.0.3）：一次「音乐从导航喇叭出来」的完整时序

用户实述：有线连接成功、拔插也恢复正常，但**出现过一次**音乐从导航声道出来。

日志（`hicar-log-20261209-095834.txt`，1.0.2 / 70）把整个过程按顺序留在了一起：

```
nav focus: guidance is talking (com.amap.hmapp); the speaker follows
audio: guidance is talking; the music lane moves to 声道 14 in 250 ms unless the phone splits the prompt out first
audio: media lane moved to 声道 14
phone audio focus: type 14, split; wants focus; usage 12 (navigation)
audio: media lane moved to 自动
audio: navigation lane started, AAC 48000 Hz, 2 channel(s), 声道 14
```

### 两个条件同时成立才会发生

1. **这次的分流通知比宽限期晚。** 08 日那次 `nav focus` 与 `type 14 split` 相隔 5 ms，250 ms 的
   `PROMPT_GRACE_MILLIS` 足够等到；09 日这一次，`type 14` 是在音乐 lane 已经挪走之后才到的。
   所以「等 250 ms」这个做法本身就不够——它是在猜手机的时序。
2. **真正的问题：播放端和路由器各存了一份「手机分流了吗」。** 这一次会话的第一包就是 bus 8，
   日志里写着 `a packet arrived on bus 8, so the phone splits its audio` —— 分流在第一个包上就已经
   被证明。但 `HiCarAudioSink` 里那份 `splitAudio` 只由**焦点消息**设置（`onPhoneAudioFocus`），
   由包证明的那条路只更新路由器，没有通知播放端。于是播放端认为「手机把播报混在音乐里」，
   按混音规则在宽限期后把音乐 lane 挪到了导航声道。

换句话说：证据在，判断也在，只是判断没送到用它的地方。

### 改法：取消这份副本

- `HiCarAudioSink` 不再自存结论，改为向会话要：`splitEvidence = { media.router.splitting }`
  （由 `HiCarAudioReceiver` 在构造时接上）。`navigationSplit()` = 焦点消息说过 ∨ 路由器说有 ∨
  导航 lane 已存在。没有副本，就没有「两者不一致」。
- `HiCarAudioRouter.splitting` 加 `@Volatile`：写它的是 UDP 线程，读它的是各 lane 的播放线程。
- **bus 0 也算证据**：手机要分流才会把播报编到 bus 0。原先只认 bus 8，而播报可能比任何音乐都早到
  ——这一次的分流证明虽然来自 bus 8，但换一场会话就可能只有 bus 0 先到。`onBus()` 现在两条总线
  都收，日志会写清是哪一条先证明的。

### 下次上车怎么确认

正常播放中让导航说话，日志里**不应**再出现 `the music lane moves to 声道 14`；
应看到 `navigation lane started … 声道 14` 与 `media lane` 各自不动。若再出现，那一行前面会紧跟着
`a packet arrived on bus 0/8, so the phone splits its audio`（说明路由器确实知道），把这一段发回来
——那就意味着还有第三条没有接到这个判断上。
