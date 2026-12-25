# Security and release signing

- **Reporting:** use GitHub private vulnerability reporting for sensitive findings. Review
  diagnostic reports before posting them publicly; never include pairing records or signing keys.
- **No bundled third-party keys.** The HiChain engine is built from Apache-2.0 OpenHarmony
  `deviceauth_lite` / `huks_lite` sources at build time (see `scripts/fetch-hichain-sources.py`);
  the repository and APK carry no accessory certificate, Apple key or vendor credential.
- **Signing identity is part of the product.** `files/hicar-huks` is encrypted against the app UID
  Android derives from the APK signature. Re-signing with a different key makes existing HiChain
  pairings unreadable. Release builds stay unsigned locally unless `ANDROID_KEYSTORE_PATH` and the
  three companion variables are supplied deliberately; see `docs/BUILD.md`.
- **No HTTP.** Every channel is a raw local TCP/UDP socket or the local `VpnService` tunnel;
  `network_security_config.xml` refuses cleartext except loopback. `usesCleartextTraffic` is not set.
- **CI secrets** are encrypted on GitHub and not exposed to fork pull requests, but anyone who can
  push a workflow change to `main` can read them — pushing to `main` is therefore equivalent to
  signing access. This trade-off is documented in `docs/BUILD.md`.
- **Exported entry points:** `HiCarHostActivity` is not exported; the launcher and settings aliases
  are in-package, the USB attach alias remains open because the system USB broadcast cannot hold a
  signature permission, and the `…action.HICAR_HOST` entry is guarded by a signature permission.

Review exported diagnostic reports before sharing: they intentionally include the connection code
and connection metadata needed to diagnose a refusal.
