# 第三方声明与许可

HiPlay 以 **GPL-3.0** 发布（全文见根目录 `LICENSE`）。它基于 shilapi 的
[xcertplay](https://github.com/shilapi/xcertplay)，感谢上游作者与以下项目：

## 协议与实现参考

- [xcertplay](https://github.com/shilapi/xcertplay)（GPL-3.0）：本项目由它改造而来；上游 README
  保留在 `docs/UPSTREAM-README.md` 与 `docs/UPSTREAM-README.zh-CN.md`。
- [huducat586/hicar-android-receiver](https://github.com/huducat586/hicar-android-receiver)（MIT）：
  媒体键转发、多指触摸快照、画面档位等做法的来源。
- [GGBondLab/OpenHC](https://github.com/GGBondLab/OpenHC)（GPL-3.0-only）：扫码配对格式、音频
  分路、主动回连、用户态 NCM、有线协议对照等参考；`docs/OPENHC_COMPARISON.md` 逐项记录采纳与未采纳。
- [LinkeZhang/OpenHC](https://github.com/LinkeZhang/OpenHC)：通话与音频处理方面的参考，用于对照
  实际行为。

## 原生认证引擎（`libhicarauth.so`）

构建时由 `scripts/fetch-hichain-sources.py` 按固定提交抓取、不随仓库提交：

- OpenHarmony `security_deviceauth`（`deviceauth_lite`）与 `security_huks`（`huks_lite`）—
  Apache-2.0
- OpenHarmony `third_party_bounds_checking_function`（securec）— Apache-2.0
- Mbed TLS 2.28.9 — Apache-2.0
- cJSON 1.7.19 — MIT

## 运行依赖

- AndroidX / Jetpack Compose — Apache-2.0
- Kotlin 标准库 — Apache-2.0
- ZXing core（二维码）— Apache-2.0

单元测试使用的 JUnit 4、Robolectric、Mockito 在测试配置中引入，不进入发行 APK。
Apache-2.0 全文见 `docs/licenses/dependencies/Apache-2.0.txt`；MIT 许可随抓取的 cJSON 源码附带。
