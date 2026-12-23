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
在 Linux / WSL 的 ALS 根目录构建。两个仓库可以放在任意位置，通过一个压缩包传递后端。

**日常只改应用**，已有后端和固件时运行 `./scripts/release.sh`。调试包用 `./gradlew assembleDebug`。

**首次导入或更新后端**，在 [qemu-gzvm](https://github.com/AnyLaySys/qemu-gzvm) 中运行 `./build.sh`，或下载 Actions 产物并解出 tar.gz。回到 ALS 后只需把包的实际路径传给脚本。

```bash
./scripts/release.sh "/任意目录/android-gzvm.tar.gz"
```

这会导入 JNI 和磁盘工具、对比能力基线并构建签名正式版。后续构建可以移走压缩包。需要同时校验调试和正式两版时，用 `./scripts/build-gzvm.sh "/任意目录/android-gzvm.tar.gz"`。

首次构建还需提供匹配的模块和固件。用 ALS_GZVM_KO 和 ALS_GZVM_FD 指定绝对路径，导入后默认复用 app/src/main/assets/ 下的 gzvm.ko 和 edk2-aarch64-gzvm.fd。模块摘要须匹配 module.sh。

- 正式版 `app/build/outputs/apk/release/als-release.apk`
- 调试版 `app/build/outputs/apk/debug/app-debug.apk`

正式版使用 R8 优化、资源压缩、签名和对齐校验。单独执行 `./gradlew assembleRelease` 只生成未签名包。需要 Android SDK Build Tools 37.0.0 和仓库外 `~/.local/share/als-signing/` 下的 `release.p12`（别名 als）与 `release.pass`。可用 ANDROID_HOME 和 ALS_SIGNING_DIR 指定路径。覆盖安装须沿用同一签名。

## 许可
详见 [LICENSE](LICENSE)
