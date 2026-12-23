# ALS
## 适用
- Android 15+ (root)
- 高通骁龙8 Elite/联发科天玑9400+及以上
## 后端
|后端|方式|说明|
|----|--------|-------------------------------------------------------------------------------|
|**Gunyah**|`-accel gunyah`|[Qualcomm Gunyah Hypervisor for QEMU](https://github.com/AnyLaySys/qemu-gunyah)|
|**GZVM**|`-accel gzvm`|[MediaTek GenieZone Hypervisor for QEMU](https://github.com/AnyLaySys/qemu-gzvm)|
## 构建
在 Linux / WSL 的 ALS 根目录，按改动范围选一条命令。无需切换仓库。

| 场景 | 命令 | 产物 |
|---|---|---|
| 只改 ALS，已有后端库、工具、固件和模块 | `./scripts/release.sh` | 签名优化正式版 |
| 首次准备 GZVM 后端或修改 qemu-gzvm | `./scripts/release.sh --gzvm` | 重编后端、同步依赖，生成调试版和签名优化正式版 |
| 只改 ALS，只要调试包 | `./gradlew assembleDebug` | 调试版 |

- 正式版 `app/build/outputs/apk/release/als-release.apk`
- 调试版 `app/build/outputs/apk/debug/app-debug.apk`

两种正式版使用相同的 R8 优化、资源压缩、签名和对齐校验。单独执行 `./gradlew assembleRelease` 只生成未签名包。需要 Android SDK Build Tools 37.0.0 和仓库外 `~/.local/share/als-signing/` 下的 `release.p12`（别名 als）与 `release.pass`。可用 ANDROID_HOME 和 ALS_SIGNING_DIR 指定路径。覆盖安装须沿用同一签名。

`--gzvm` 要求同级的 [qemu-gzvm](https://github.com/AnyLaySys/qemu-gzvm) 已配置 NDK 和交叉编译依赖。它调用后端的 build-android-bundle.sh，再用 build-gzvm.sh 同步 JNI、磁盘工具、能力表和固件并校验 APK。已有 Actions 产物可直接执行 `./scripts/build-gzvm.sh /path/to/android-gzvm.tar.gz`。这两条后端流程都需要已有的匹配模块和 edk2 固件，可用 ALS_GZVM_KO 和 ALS_GZVM_FD 指定，不会重编内核或固件。

## 许可
详见 [LICENSE](LICENSE)
