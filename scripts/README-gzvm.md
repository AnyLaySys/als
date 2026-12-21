# ALS 调试包更新

请在原先构建 ALS 的机器和用户下操作，保留原来的 Gradle 调试签名。使用带有 jniLibs/arm64-v8a 的 QEMU Android 构建产物。需要 Python 3、binutils 和项目要求的 Android SDK、NDK、JDK。

运行 `scripts/build-gzvm-debug.sh "$BUNDLE"` 可执行下方构建与校验。附加 `--install` 会在证书一致后覆盖安装，操作前请关闭虚拟机。

```sh
python3 scripts/stage-gzvm.py "$BUNDLE"
./gradlew :app:assembleDebug
APK=app/build/outputs/apk/debug/app-debug.apk
python3 scripts/stage-gzvm.py "$BUNDLE" --apk "$APK"
```

脚本校验 arm64 ELF、JNI 入口及动态依赖。若遇到已有的不同版本，先备份原有 JNI 目录，保留其他后端的库。APK 中的库必须与原文件或同版 Linux NDK 的 llvm-strip --strip-unneeded 输出逐字节一致。

在安装前对比两个 APK 的证书。若签名不同，请回到原构建环境，不要卸载应用。

```sh
set -eu
adb pull "$(adb shell pm path sui.k.als | tr -d '\r' | sed -n '1s/^package://p')" installed-als.apk
cert() {
    apksigner verify --print-certs "$1" > "$1.certs"
    sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$1.certs"
}
old=$(cert installed-als.apk)
new=$(cert "$APK")
test -n "$old" && test "$old" = "$new" || exit 1
adb install -r "$APK"
```

VMNative.load 使用 APK 中的 libqemu-gzvm.so。固件和 ROM 默认位于 /data/local/tmp/als/qemu-gzvm。独立测试目录中的 QEMU 不影响 ALS。测试请另选临时写时复制磁盘。启动后检查虚拟机进程加载的库和实际网卡中断模式。

## 双版本构建

在 WSL 中设置 ANDROID_HOME 并安装 JDK 25、SDK 37.1、Build Tools 37.0.0、NDK 30.0.15729638 和 CMake 4.1.2。
运行 `scripts/build-gzvm.sh "$BUNDLE"` 会打包同一套 QEMU JNI 库，检查 APK 签名、ZIP 对齐和库内容。
调试版位于 app/build/outputs/apk/debug/app-debug.apk，使用 Gradle 默认调试密钥。
正式版位于 app/build/outputs/apk/release/als-release.apk，开启 R8、资源裁剪及本地 C 库 ThinLTO。
直接运行 assembleRelease 只生成未签名包。脚本另用 apksigner 读取 ALS_SIGNING_DIR（默认 ~/.local/share/als-signing）中的 release.p12（别名 als）和 release.pass。
密钥和口令文件只允许构建用户读取，需在仓库外安全备份。保留对应的 R8 mapping 和原生符号表用于崩溃定位。
两版包名相同、签名不同，不能直接覆盖彼此。脚本不自动卸载或清除数据。

## 更新手机现有的默认 GZVM 固件

仅用于从旧版 0e611fd5 升级到 edk2-aarch64-gzvm ea45227be 的 CI 固件。将该构建的 fd 文件放到手机 /data/local/tmp/edtlb-ci.fd，关闭虚拟机并保持 ALS 前台，再通过 adb shell su -c sh 的标准输入运行 scripts/update-gzvm-uefi.sh。脚本校验两个 SHA-256，保留同目录 .bak-0e611fd5 备份并原子替换默认文件。自定义路径、其他版本和 UEFI 变量均保持原样。此操作独立于 APK 安装。
