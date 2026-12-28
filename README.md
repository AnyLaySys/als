# ALS

## 适用
- Android 15+（root）
- 高通骁龙 8 Elite / 联发科天玑 9400+ 及以上

## 后端
| 后端 | 方式 | 说明 |
| --- | --- | --- |
| **Gunyah** | `-accel gunyah` | [Qualcomm Gunyah Hypervisor for QEMU](https://github.com/AnyLaySys/qemu-gunyah) |
| **GZVM** | `-accel gzvm` | [MediaTek GenieZone Hypervisor for QEMU](https://github.com/AnyLaySys/qemu-gzvm) |

## 文档

[操作速查](docs/quick-start.md) · [终端命令](docs/als-cli.md) · [性能调研与验证](docs/performance.md)

## 构建

在 Linux / WSL 的 ALS 根目录执行：

- 只改应用（已有后端库和固件）：`./scripts/release.sh`（正式版），`./gradlew assembleDebug`（调试版），或 `./build-all.sh --apk-only`（同时构建两版到 `dist/`）。
- 导入新编好的 GZVM 后端压缩包：`./scripts/release.sh /path/to/android-gzvm.tar.gz`，需要同时验证调试版和正式版用 `./scripts/build-gzvm.sh /path/to/android-gzvm.tar.gz`。
- 从源码构建 GZVM 相关组件（`qemu-gzvm`、`virtio-kbase`、`gzvm.ko`、`edk2-aarch64-gzvm`、客户机驱动）及双版 APK：见 [BUILD.md](BUILD.md)。

产物路径：
- 正式版：`app/build/outputs/apk/release/als-release.apk`（`./build-all.sh` 同时复制到 `dist/als-release.apk`）
- 调试版：`app/build/outputs/apk/debug/app-debug.apk`（`./build-all.sh` 同时复制到 `dist/als-debug.apk`）

正式版开启 R8 压缩、对齐校验与签名。未配置外部签名目录时默认使用仓库内 `app/als-local.jks`；外部签名可通过 `ALS_SIGNING_DIR`（`release.p12` / `release.pass`）或 `ALS_KEYSTORE_FILE` 指定。覆盖安装需保持签名一致。

## 许可
详见 [LICENSE](LICENSE)
