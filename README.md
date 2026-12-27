# ALS

## 适用
- Android 15+（root）
- 高通骁龙 8 Elite / 联发科天玑 9400+ 及以上

## 后端
| 后端 | 方式 | 说明 |
| --- | --- | --- |
| **Gunyah** | `-accel gunyah` | [Qualcomm Gunyah Hypervisor for QEMU](https://github.com/AnyLaySys/qemu-gunyah) |
| **GZVM** | `-accel gzvm` | [MediaTek GenieZone Hypervisor for QEMU](https://github.com/AnyLaySys/qemu-gzvm) |

## 构建

完整五仓库一条龙构建说明、客户机多发行版驱动打包与 CI 流程见 [BUILD.md](BUILD.md)。

常用命令（在 ALS 根目录执行）：

```bash
# 只编调试版 + 正式版双 APK（已有 assets / jniLibs）
./build-all.sh --apk-only

# 一条龙全量构建（EDK2 + gzvm.ko + virtio-kbase + qemu-gzvm + Guest Mesa + 双 APK）
./build-all.sh --all

# 导入已编好的 android-gzvm.tar.gz 并校验调试/正式双包
./scripts/build-gzvm.sh /path/to/android-gzvm.tar.gz
```

产物位置：
- 调试版：`dist/als-debug.apk`（及 `app/build/outputs/apk/debug/app-debug.apk`）
- 正式版：`dist/als-release.apk`（及 `app/build/outputs/apk/release/als-release.apk`）

默认使用仓库内置的 `app/als-local.jks` 签名，覆盖安装签名一致；如需正式发布密钥，可配置 `ALS_SIGNING_DIR`（`release.p12` / `release.pass`）或 `ALS_KEYSTORE_FILE` 环境变量。

## 许可
详见 [LICENSE](LICENSE)
