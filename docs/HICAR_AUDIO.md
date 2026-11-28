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
