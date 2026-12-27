# 全栈构建说明

整套虚拟化方案由五个仓库组成，均使用 `main` 分支：

| 仓库 | 作用 | 一键脚本 |
| --- | --- | --- |
| [Alhkxsj/virtio-kbase](https://github.com/Alhkxsj/virtio-kbase) | Mali kbase Native Context 宿主机静态库 | `./build.sh` |
| [AnyLaySys/qemu-gzvm](https://github.com/AnyLaySys/qemu-gzvm) | Android ARM64 QEMU（含 GZVM / virtio-kbase / VirGL）与 `gzvm.ko` 补丁 | `./build.sh` |
| [AnyLaySys/edk2-aarch64-gzvm](https://github.com/AnyLaySys/edk2-aarch64-gzvm) | ArmVirtGzvm UEFI 固件 | `./make.sh RELEASE` |
| [Alhkxsj/mesa-virtio](https://github.com/Alhkxsj/mesa-virtio) | 客户机 PanVK Vulkan + Zink OpenGL/EGL 驱动 | `./build-guest.sh` |
| [AnyLaySys/als](https://github.com/AnyLaySys/als) | Android 端应用与总装构建流 | `./build-all.sh` |

推荐放在同一上级目录（例如 `~/gzvm/`），也可以单独克隆；缺省目录在脚本里会自动拉取。

## 一条龙本地构建

在 `als` 根目录执行：

```bash
# 全量构建：EDK2 + gzvm.ko + virtio-kbase + qemu-gzvm + Guest Mesa + Debug/Release 双包
./build-all.sh --all

# 只构建缺失产物并打包双 APK（已有 assets/jniLibs 时最快）
./build-all.sh

# 只重编 APK（改 Kotlin/UI 后使用）
./build-all.sh --apk-only
```

产物输出在 `als/dist/`：
- `als-debug.apk`（调试版）
- `als-release.apk`（正式版，R8 压缩 + 对齐校验 + 签名）
- `guest-drivers/`（开启 `--with-guest` 或 `--all` 时生成）

签名默认使用仓库内的 `app/als-local.jks`（如需自定义正式签名，可放置 `~/.local/share/als-signing/{release.p12,release.pass}` 或设置 `ALS_KEYSTORE_FILE`、`ALS_STORE_PASS`、`ALS_KEY_ALIAS`、`ALS_KEY_PASS`）。

## 各组件单独构建

### 1. virtio-kbase

```bash
cd virtio-kbase
./build.sh            # 宿主机编译 + 离线单测
./build.sh --android  # Android ARM64 静态库
```

### 2. qemu-gzvm 与 gzvm.ko

```bash
cd qemu-gzvm
./build.sh                  # 编译 QEMU + 依赖库 + virtio-kbase -> build/android-gzvm.tar.gz
BUILD_GZVM_KO=1 ./build.sh  # 额外从 MT6991 6.6.89 内核源码编译 perf 版 gzvm.ko -> build/out/gzvm.ko
```

`gzvm.ko` 补丁位于 `qemu-gzvm/scripts/gzvm-module/`，在 `Alhkxsj/android_kernel_oneplus_mt6991` 源码上依次应用 `idle-irq.patch`、`lifecycle.patch`、`perf.patch`。也可以单独运行：

```bash
cd qemu-gzvm/scripts/gzvm-module
bash prepare.sh /path/to/android_kernel_oneplus_mt6991 /tmp/kobj mt6991-6.6.89.config.gz
bash build.sh   /path/to/android_kernel_oneplus_mt6991 /tmp/kobj /tmp/kout perf reference
```

### 3. EDK2 固件

```bash
cd edk2-aarch64-gzvm
./make.sh RELEASE
# 产物: Build/ArmVirtGzvm-AArch64/RELEASE_GCC5/FV/edk2-aarch64-gzvm.fd
```

### 4. 客户机 GPU 驱动（mesa-virtio）

在 ARM64 Linux 环境执行：

```bash
cd mesa-virtio
./build-guest.sh --all   # 同时打出 Debian/Ubuntu .deb、Arch .pkg.tar.zst、通用 .tar.gz、Alpine APKBUILD
```

各发行版客户机安装方式：
- **Debian / Ubuntu**：`sudo dpkg -i virtio-kbase-guest_*_arm64.deb`
- **Arch Linux ARM**：`sudo pacman -U virtio-kbase-guest-*-aarch64.pkg.tar.zst`（或用 `packaging/arch/PKGBUILD` 本地 `makepkg -si`）
- **Fedora / openSUSE / Void（glibc）**：解压 `virtio-kbase-guest-*-aarch64-glibc.tar.gz` 后执行 `sudo ./install.sh`
- **Alpine Linux（musl）**：解压 `virtio-kbase-guest-*-alpine-apkbuild.tar.gz`，在 Alpine 内运行 `abuild -r` 后用 `apk add --allow-untrusted` 安装

安装脚本通过 PCI `1af4:1050` BAR4 ≥ 64 MiB 自动识别 `virtio-gpu-kbase-pci`，仅在启用 Mali Native Context 时生效，切回 VirGL 不受影响。

## GitHub Actions 自动化

`.github/workflows/build-all.yml` 在推送到 `main`、手动触发或打 `v*` 标签时并行编译：
1. `qemu-gzvm` + `virtio-kbase`
2. `edk2-aarch64-gzvm.fd`
3. `gzvm.ko`（MT6991 6.6.89 `perf`）
4. `mesa-virtio` 多发行版客户机驱动包（ARM64 runner）
5. `als-debug.apk` 与 `als-release.apk`

打 `v*` 标签时自动汇总到 GitHub Release。

## 本地环境要求

- Linux x86_64 或 aarch64
- Android SDK `platforms;android-37`、`build-tools;37.0.0`、`cmake;4.1.2`、NDK `30.0.15729638`
- JDK 25（与 `app/build.gradle.kts` 一致）
- 编译 `qemu-gzvm`：`meson`、`ninja`、`patchelf`、`pkg-config`、`cmake`、`python3`
- 编译 `gzvm.ko`：`clang`、`lld`、`llvm`、`bc`、`bison`、`flex`、`libelf-dev`、`libssl-dev`
- 编译 `edk2`：`acpica-tools`、`uuid-dev`、`gcc-aarch64-linux-gnu`（ARM64 宿主机直接用本机 `gcc`）
