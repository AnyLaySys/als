# 构建说明

ALS 本身支持 Gunyah 和 GZVM 两个虚拟化后端，应用层（Kotlin/Compose）和原生后端分开维护。

## 环境要求

- Linux（x86_64 或 aarch64）
- JDK 25
- 用户态网络需要 Go 1.26.3 或更新版本、patch 和 Android NDK。首次构建需要下载锁定版本的 gvisor-vswitch 和 Go 模块。可用 `GVSWITCH_SRC` 指向含指定提交的本地 Git 仓库。
- Android SDK：`platforms;android-37`、`build-tools;37.0.0`、`cmake;4.1.2`、NDK `30.0.15729638`
- 编译 `qemu-gzvm`：`cmake`、`git`、`make`、`meson`、`ninja`、`patchelf`、`perl`、`pkg-config`、`python3`
- 编译 `gzvm.ko`：`clang`、`lld`、`llvm`、`bc`、`bison`、`flex`、`libelf-dev`、`libssl-dev`
- 编译 `edk2-aarch64-gzvm`：`acpica-tools`、`uuid-dev`、`gcc-aarch64-linux-gnu`（aarch64 宿主机直接用本机 `gcc`）

`scripts/build-switch.sh` 从 [AnyLaySys/gvisor-vswitch](https://github.com/AnyLaySys/gvisor-vswitch)（独立导入自 Droid-VM，保留上游历史与 Apache-2.0 许可）提交 `329fab1a5c36e85900c5648d9970b252a38cca67` 导出临时源码，添加 ALS 的标准输入输出适配器、Android 网络绑定补丁和 DHCP 选项 26。输出 `app/src/main/jniLibs/arm64-v8a/libalswitch.so` 使用 CGO 构建为 Android arm64 PIE，依赖系统 libandroid.so。Gradle 使用解压式 JNI 打包以便从应用的 nativeLibraryDir 启动。`build-all.sh` 和 `scripts/release.sh` 会在文件缺失或交换机源码更新时补编。

## 仅构建应用（Gunyah / GZVM 通用）

仓库内已有后端 JNI 库和固件时，直接编译 APK：

```bash
# 同时构建调试版和正式版到 dist/
./build-all.sh --apk-only

# 仅构建正式版（带签名与对齐校验）
./scripts/release.sh

# 仅构建调试版。首次构建或修改交换机适配器后，先生成 arm64 交换机。
./scripts/build-switch.sh
./gradlew :app:assembleDebug
```

输出文件：
- `dist/als-debug.apk`（`app/build/outputs/apk/debug/app-debug.apk`）
- `dist/als-release.apk`（`app/build/outputs/apk/release/als-release.apk`）

签名顺序：
1. 若存在 `~/.local/share/als-signing/{release.p12,release.pass}`（或通过 `ALS_SIGNING_DIR` 指定），使用外部签名。
2. 若设置了 `ALS_KEYSTORE_FILE`（配合 `ALS_STORE_PASS`、`ALS_KEY_ALIAS`、`ALS_KEY_PASS`），使用指定 keystore。
3. 否则使用仓库内置的 `app/als-local.jks`。

## 导入后端构建产物

Gunyah 与 GZVM 后端均可单独编译后导入：

- 导入 `qemu-gzvm` 产物包：
  ```bash
  ./scripts/release.sh /path/to/android-gzvm.tar.gz
  # 或同时校验调试版与正式版
  ./scripts/build-gzvm.sh /path/to/android-gzvm.tar.gz
  ```
- 指定内核模块与固件（可选，默认复用 `app/src/main/assets/` 下的文件）：
  ```bash
  ALS_GZVM_KO=/path/to/gzvm.ko ALS_GZVM_FD=/path/to/edk2-aarch64-gzvm.fd ./scripts/release.sh
  ```

## GZVM 后端源码构建

GZVM 后端涉及以下仓库（均使用 `main` 分支），默认期望位于同一上级目录，缺失时构建脚本会自动克隆：

| 仓库 | 说明 | 编译命令 |
| --- | --- | --- |
| [AnyLaySys/qemu-gzvm](https://github.com/AnyLaySys/qemu-gzvm) | GZVM QEMU（含 VirGL 与 virtio-kbase）及 `gzvm.ko` 补丁 | `./build.sh` |
| [Alhkxsj/virtio-kbase](https://github.com/Alhkxsj/virtio-kbase) | Mali kbase 宿主机静态库（由 `qemu-gzvm` 链接） | `./build.sh --android` |
| [AnyLaySys/edk2-aarch64-gzvm](https://github.com/AnyLaySys/edk2-aarch64-gzvm) | ArmVirtGzvm UEFI 固件 | `./make.sh RELEASE` |
| [Alhkxsj/mesa-virtio](https://github.com/Alhkxsj/mesa-virtio) | 客户机 PanVK / Zink GPU 驱动（可选，启用 Mali 加速时需要） | `./build-guest.sh --all` |

在 ALS 根目录可用 `./build-all.sh` 串联构建：

```bash
# 按需组合
./build-all.sh --with-qemu              # 重编 qemu-gzvm + virtio-kbase 并打包 APK
./build-all.sh --with-edk2 --with-ko    # 重编 EDK2 固件与 gzvm.ko 并打包 APK
./build-all.sh --all                    # 构建上述全部组件、客户机驱动包与双版 APK
```

`gzvm.ko` 补丁在 `qemu-gzvm/scripts/gzvm-module/`，基于 `Alhkxsj/android_kernel_oneplus_mt6991` 依次打上 `idle-irq.patch`、`lifecycle.patch`、`perf.patch`。在 `qemu-gzvm` 中执行 `BUILD_GZVM_KO=1 ./build.sh` 可同时产出 `build/out/gzvm.ko`。

## GitHub Actions

`.github/workflows/build-all.yml` 在推送到 `main`、手动触发或打 `v*` 标签时运行，并行构建 `qemu-gzvm`（含 `virtio-kbase`）、`edk2-aarch64-gzvm.fd`、`gzvm.ko`、`mesa-virtio` 客户机驱动包，最后汇总构建 `als-debug.apk` 与 `als-release.apk`。
