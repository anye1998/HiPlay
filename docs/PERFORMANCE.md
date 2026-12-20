# 性能与占用：热路径审查

这一份记的是「每小时发生最多次的那几段代码」各自花多少，以及哪些已经改掉、哪些故意没动。
车机上的 CPU/GC 数字**没有实测**（没有采集手段），所以每项都分开写：改前改后由代码结构
算出来的分配量、桌面 JVM 上的微测、以及未验证的部分。

## 方法

按「发生频率 × 每次分配/拷贝」排序，重点看会话期间真正在跑的媒体路径（视频、音频、加密、
随速取数）。静止时没有按秒轮询的后台任务，常驻的只有 BLE 广播这类事件驱动的等待，不在本次范围。
频率取自一次 1.1.3 实车会话的实际码率：视频 4800 kbps、音频 AAC 48 kHz、RTP 记录约 1400 字节。

| 路径 | 频率 | 改前每次成本 | 处理 |
| --- | --- | --- | --- |
| 视频 RTP 记录 → 访问单元（HiSight） | ~430 条/秒 | 每条：新建 1400 B 数组 + 清零 + 写 BAOS；每帧另 4 份整帧拷贝（~100 KB） | 已改（见下） |
| AES-CTR 记录加解密 | ~480 次/秒（视频+音频） | 每次 `Cipher.getInstance` + `copyOfRange` + `copyOf` + `doFinal` ≈ 7.8 KB | 已改 |
| 音频 UDP 收包 | ~50 包/秒 | 每包 `DatagramPacket` + `Arrays.copyOf` + cipher 两次拷贝 | 已改 |
| 车速 adb 轮询（随速音量开着时） | 4 次/秒 | 每 250 ms 一次 adb `OPEN shell:`，adbd **fork 一个 shell 进程** | 改为 1 次/秒 |
| 控制面心跳 / 空读唤醒 | 心跳 1 次/秒，`soTimeout` 250 ms | 4 次/秒空唤醒 | 未动（收益小） |
| 麦克风上行打包 | 通话/语音时 ~50 包/秒 | 每包 2 次小数组拷贝 | 未动（仅通话时） |
| BLE 广播 | 会话外常开 | `ADVERTISE_MODE_LOW_LATENCY` + `HIGH` 功率 | 未动（需实车验证） |

## 改了什么

### 1. `HiCarRecordCipher`：一个 `Cipher` 复用 + 按偏移解密

- 以前每次 `decrypt`/`encrypt` 都 `Cipher.getInstance("AES/CTR/NoPadding")`（provider 查找 + 分配），
  再 `copyOfRange(IV 之后)` + `copyOf(IV)` 复制两次输入。
- 现在每个 `HiCarRecordCipher` 只建一次 `Cipher`，每条记录只 `init`（IV 由
  `IvParameterSpec(source, offset, 16)` 直接指向调用方缓冲区，`doFinal(input, offset, length)` 直接读
  偏移）。所有方法本来就是 `@Synchronized`，共享实例安全；`clear()` 一并丢掉 `engine`/`keySpec`。
- 新增 `decrypt(record, offset, length)`：调用方可以拿 socket 接收缓冲直接解，无需先截断复制。

### 2. 视频路径：一条访问单元只剩一次整帧拷贝

以前从 RTP 到解码器输入，每帧经过：`ByteArrayOutputStream.toByteArray()` → `copyOfRange(pes)`
→ 解密内部 `copyOfRange` + `copyOf` → `doFinal` → `HiCarVideoSink.offer` 的 `data.copyOf()`，
共 5 份整帧拷贝、5 次整帧大小的分配。现在：

- `HiCarHiSightMedia` 用自己的一块可增长缓冲区累积 PES（`partBytes` + `copyInto`），不再每次
  `toByteArray()`；PES 校验、解密都按偏移在缓冲上做；
- 解密出的明文直接交给回调（**所有权转移**），`HiCarVideoSink.offer` 不再 `copyOf`，它负责清零：
  入队、丢弃、类型不对、被拒绝四条路径都会在返回前 `fill(0)`；worker 在 `queueInputBuffer` 之后、
  `releaseCodec` 清队时清零。回调抛异常时（会话过期/拒收）由 `HiCarHiSightMedia` 清零后重抛。
- 接收循环 `HiCarHiSightClient.receiveMedia` 复用一个按需增长的 record 缓冲和 4 字节头缓冲，
  不再每条记录 `ByteArray(length)`；`packet(packet, length, onFrame)` 以长度定界。
- 退出时缓冲区整块清零，不把明文残留在内存里（和原来"拷一份再清零"的强度一致）。

### 3. 音频 UDP：复用 `DatagramPacket`，按偏移解密

`HiCarAudioReceiver.receive` 每包新建 `DatagramPacket(buffer)` 并 `Arrays.copyOf(buffer, length)`
一次。现在线程内一个 `DatagramPacket` 复用（每次收包前重置 `length = buffer.size`），
`HiCarAudioMedia.decrypt(buffer, cipher, 0, datagram.length)` 直接从 64 KiB 缓冲按长度解。

### 4. 车速 adb 轮询：250 ms → 1 秒

`BydClusterSpeedReader` 的 `scheduleWithFixedDelay` 从 4 Hz 降到 1 Hz：增益曲线每秒才求一次值
（`HiCarSpeedMonitor.TICK_MILLIS = 1000`），新鲜度窗口是 4 秒，250 ms 的采样里四分之三从没被读到过。
每次轮询是一个 adb shell 流，adbd 会为它 fork 一个进程。现在为原来的 1/4。
「试读一次」的 6 秒窗口仍能拿到约 6 个采样。

## 实测（桌面 JVM Temurin 25，单线程，预热后均值）

微测是临时测试（已删），用 `ThreadMXBean.getThreadAllocatedBytes` 数本线程分配字节数：

| 测量 | 改前（同算法旧写法） | 改后 |
| --- | --- | --- |
| AES-CTR 解一条 1 400 B 记录 | 7 954 B / 次，5 µs | **1 528 B / 次，< 1 µs** |
| AES-CTR 解一条 20 000 B 记录 | 44 609 B / 次，6 µs | **20 128 B / 次，1 µs** |
| `HiCarHiSightMedia.packet` 出 20 000 B 访问单元 | 按旧代码逐项相加约 100 KB / 帧 | **20 151 B / 帧**（只剩明文本身） |

换算到一次会话（只算结构上确定的部分，不含 GC 与 ARM 差异）：

- 加密层：~480 次/秒 × ~6.3 KB ≈ **少分配 3 MB/秒**；
- 视频整帧：60 帧/秒 × ~80 KB ≈ **少分配 4.8 MB/秒**，每帧少 4 次整帧 memcpy；
- 视频记录：~430 条/秒 × ~1.4 KB ≈ **少分配 0.6 MB/秒**；
- adb：随速音量开启时 shell 进程 fork 4 次/秒 → 1 次/秒。

以上是分配量/拷贝次数，不等于 CPU 降了同样的比例；车机实际 CPU、GC 停顿、温度未测。

## 刻意没有改的

- **BLE 广播档位**（`ADVERTISE_MODE_LOW_LATENCY`、`TX_POWER_HIGH`）：这是 12-08 实车调通的发现路径，
  降档的省电收益要拿实车重新验证发现成功率，不动。
- **各 socket 的 `soTimeout`**（DMSDP 控制 250 ms、音频 500 ms、HiSight 控制 1 s）：空转时合计约 7 次
  唤醒/秒，降到 4 次左右收益很小，而它们同时是心跳与 `active()` 的检查节奏，不动。
- **控制面 `HiCarHiSightWire.feed` / `HiCarControlSession.feed` 的 `join`**：消息量每秒个位数，不动。
- **麦克风打包 `HiCarMicPacketizer.pcm/aac`** 与 `HiCarAudioMedia.receive` 的每包 `List`：只在通话/
  语音时才有量，每条几十字节级，不动。
- **触摸/按键编码 `HiCarUiInputEncoder`**：拖动时 60–120 次/秒，每次拼 3–4 个小数组（几十到几百
  字节），属于低频小量；加密那一半已随 `HiCarRecordCipher` 变快，编码本身不动。
- **视频解码线程的空闲轮询**：无帧时三个 5 ms 超时会形成 ~66 次/秒的空转（`dequeueInputBuffer` /
  `dequeueOutputBuffer` 各有 5 ms 超时），暂停时才有；调大超时会给 60 fps 加延迟，解码节奏又是在车
  上调通的，不动。
- **H.264 硬解本身**是这套接收端最大的耗电/CPU 来源，它由 MediaCodec 决定；想省电用设置里的
  「画面质量 / 帧率 / 分辨率」档位（`HiCarVideoSettings`），不是代码里能抠的。

## 验证边界

- 单测：shared 420 + common 44 = **464 全绿**（新增 7 条：偏移解密、单实例复用、clear 后拒绝、
  复用缓冲限长、回调拒收清零、100 KB 跨包增长、音频按偏移解包）。
- lint 三模块 0 error；`:mobile:assembleDebug` 通过。
- **未实车、未上模拟器跑过会话**：本次改的是媒体收包/解密/入队路径，第一次上车要确认画面、
  音频、触摸与之前一致。
