# HiPlay 1.1.4

这一版做两件事：把会话热路径（收包 → 解密 → 入队）上重复的分配和整帧拷贝去掉，以及把 1.1.3 漏掉的
声音总览页那行摘要补成和二级页一致。没有协议、连接、音频通路的行为改动。

**1.1.4 没有在实车上跑过**：性能改动的数字来自桌面 JVM 微测和代码结构，空闲文案是在模拟器上
看的。装到车上后，画面、声音、触摸和之前一致是最先要确认的事。详见文末「没验证的部分」。

## 改了什么

### 媒体热路径：少分配、少拷贝

细节与测量方法见 `docs/PERFORMANCE.md`。

- **每条记录不再新建一次 `Cipher`**：`HiCarRecordCipher` 以前每次加解密都
  `Cipher.getInstance("AES/CTR/NoPadding")`、再用 `copyOfRange` 切密文、`copyOf` 拷 IV。视频路径
  每秒几百条 RTP 记录，每条都走一遍。现在每个实例只建一次 `Cipher`（方法本来就全
  `synchronized`），IV 用 `IvParameterSpec(source, offset, 16)` 直接指向接收缓冲，
  `doFinal(input, offset, length)` 按偏移读；新增 `decrypt(record, offset, length)`。
  桌面 JVM 实测：1 400 字节记录一次 **7 954 → 1 528 字节**分配。
- **一个视频访问单元从拷贝 5 遍降到 1 遍**：`HiCarHiSightMedia` 用自己的可增长缓冲累积 PES，
  不再每帧 `ByteArrayOutputStream.toByteArray()`，并按偏移解密；`HiCarHiSightClient.receiveMedia`
  复用一块 `record` 缓冲读取每条 RTP；`HiCarVideoSink.offer` 直接接管解密出的数组，不再
  `copyOf`，由它负责在入队、丢弃、类型不对、被拒、回调抛异常五条路径上清零。20 000 字节的
  访问单元：按旧代码相加约 **100 KB/帧** 分配，改后 **20 151 字节**（就是明文本身）。
- **音频 UDP 复用接收对象**：一个线程复用一个 `DatagramPacket`，收包前重置 `length`，解密按偏移读，
  不再每包新建 `DatagramPacket` 并 `Arrays.copyOf(buffer, length)`。
- **车速 adb 轮询从每秒 4 次降到 1 次**：增益曲线 1 Hz 求值、新鲜度窗口 4 秒，旧代码 4 次采样里
  3 次没人读，而每次轮询都要 adbd fork 一个 shell。试读 6 秒窗口仍能拿到约 6 个采样。

这是分配量和拷贝次数的下降，不等于车机 CPU/温度按同比例下降；车机上没有测过 CPU 与 GC。

### 声音总览页的摘要行

- 1.1.3 给了车速二级页状态卡两句空闲文案（`未在读取：还没连上手机` / `本次会话没有在读取车速`），
  但**声音总览页卡片下那行摘要**没改，没连手机时仍画 `0 km/h，来源 无，当前增益 +0.0 dB`——正是
  1.1.3 要解决的那个误读。现在两处用同一对文案，由 `inSession` 决定。
  新增 `HiCarSettingsScreenTest.theSoundOverviewDrawsBothSilencesAndTheLiveLine`，把「运行/空闲 ×
  有会话/无会话」四种组合各画一遍。

### 文档

- `docs/` 删掉 62 个未引用的 pre-1.0 CarPlay/DiPlay 文件（0.2.9–0.2.22 发行说明、验证/兼容/翻译
  文档、旧审计、旧截图、v1/v2 原型），75 → 27 个文件；`CHANGELOG.md` 保留 0.2.x 条目并加历史说明。
- `README.md`、`docs/INSTALL.md`、`docs/PRIVACY.md`、`SECURITY.md`、`docs/THIRD_PARTY_NOTICES.md`
  重写为 HiPlay 的现状（此前仍是上游 CarPlay 时代的文字），README 截图换成 1.1.3/1.1.4 的车速页。

## 发布用的包

发行资产是 **`hiplay-1.1.4.apk`**（versionCode **79**，`versionName 1.1.4`，11 441 516 字节，
sha256 `23aab01184a45804257ff6d75442deb0bfe789d0662865e0f1f80cf79c49ff7c`），`release` 变体
（`android:debuggable=false`），签名 SHA-1 `fc212363…58c`——和车机上装的同一把密钥，可以覆盖
1.0.x / 1.1.x 直接安装，HiChain 配对不会掉。

## 没验证的部分

- **整版没有在实车上运行过。** 媒体路径改动只经过 465 条单测（shared 420 + common 45，其中 7 条对应
  本次偏移解密、复用缓冲、所有权转移与清零）和桌面 JVM 微测；lint 三模块 0 error。
- 声音总览页摘要行与车速页在模拟器（MuMu 1920×1080）上安装并看过，但模拟器没有手机会话，
  `inSession=true` 那半句只有绘制单测。
- 1.1.3 起就未实车验证的项目依旧：主动回连之外的「试读一次」、`等待轮速` 后的 adb 结论；以及
  1.1.1 的有线断连自动恢复。其余未处理项见 `docs/RELEASE-NOTES-1.1.2.md` 末节。

## 安装

`adb install -r hiplay-1.1.4.apk`，或把 APK 拷到车机上点安装。首次打开后按「开始」；已经配过对的
手机不需要重新配对。

## 许可与来源

GPL-3.0-only。接收端协议实现参考 `GGBondLab/OpenHC`（同为 GPL-3.0-only），音频/按键/画面档位等
移植处均在源文件注释与 `docs/OPENHC_COMPARISON.md` 里注明。
