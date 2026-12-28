"""Install QEMU's Android JNI bundle before running :app:assembleDebug."""
import argparse
import os
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tarfile
import tempfile
import zipfile

root = Path(__file__).resolve().parents[1]
dest = root / "app/src/main/jniLibs/arm64-v8a"
cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument("bundle", type=Path)
cli.add_argument("--apk", type=Path, help="verify packaged libraries instead of staging")
args = cli.parse_args()
prefix = "jniLibs/arm64-v8a/"
libs = {}
with tarfile.open(args.bundle) as archive:
    for member in archive:
        if not member.name.startswith(prefix) or member.isdir():
            continue
        name = member.name[len(prefix):]
        if not member.isfile() or not re.fullmatch(r"lib[\w.+-]+\.so", name) or name in libs:
            raise SystemExit(f"Invalid JNI entry: {member.name}")
        libs[name] = archive.extractfile(member).read()

system = set("libc.so libdl.so libm.so liblog.so libandroid.so libaaudio.so libz.so libEGL.so libGLESv2.so libGLESv3.so libvulkan.so libOpenSLES.so libnativewindow.so".split())
with tempfile.TemporaryDirectory() as tmp:
    for name, data in libs.items():
        if data[:6] != b"\x7fELF\x02\x01" or data[16:20] != b"\x03\x00\xb7\x00":
            raise SystemExit(f"Expected ARM64 shared object: {name}")
        path = Path(tmp) / name
        path.write_bytes(data)
        elf = subprocess.check_output(["readelf", "-dW", path], text=True)
        missing = set(re.findall(r"\(NEEDED\).*?\[(.*?)\]", elf)) - libs.keys() - system
        if missing:
            raise SystemExit(f"{name} missing {missing}")
    main = Path(tmp) / "libqemu-gzvm.so"
    if not main.exists() or b" JNI_OnLoad" not in subprocess.check_output(["nm", "-D", "--defined-only", main]):
        raise SystemExit("Missing GZVM JNI entry point")
if args.apk:
    with zipfile.ZipFile(args.apk) as apk:
        firmware = root / "app/src/main/assets/edk2-aarch64-gzvm.fd"
        if not firmware.stat().st_size or apk.read("assets/" + firmware.name) != firmware.read_bytes():
            raise SystemExit("APK firmware differs from staged GZVM firmware")
        for name, data in libs.items():
            packed = apk.read("lib/arm64-v8a/" + name)
            if packed == data:
                continue
            # AGP strips prebuilt JNI libraries with the app's NDK.
            sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android/Sdk"))
            ndk = re.search(r'ndkVersion = "([^"]+)"', (root / "app/build.gradle.kts").read_text())[1]
            strip = sdk / "ndk" / ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
            with tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / name
                path.write_bytes(data)
                subprocess.run([strip, "--strip-unneeded", path], check=True)
                expected = path.read_bytes()
            if packed != expected:
                raise SystemExit(f"APK differs: {name}")
else:
    dest.mkdir(parents=True, exist_ok=True)
    manifest = root / "app/build/gzvm-jni.json"
    previous = json.loads(manifest.read_text()) if manifest.exists() else {}
    if set(previous) - libs.keys():
        raise SystemExit("Bundle removed a dependency. Review old JNI files before updating.")
    hashes = {name: hashlib.sha256(data).hexdigest() for name, data in libs.items()}
    for name, data in libs.items():
        target = dest / name
        if target.exists() and hashlib.sha256(target.read_bytes()).hexdigest() not in (
            hashes[name], previous.get(name)
        ):
            raise SystemExit(f"Back up previous libraries before replacing {target}")
    for name, data in libs.items():
        target = dest / name
        if not target.exists() or target.read_bytes() != data:
            with tempfile.NamedTemporaryFile(dir=dest, delete=False) as output:
                output.write(data)
            Path(output.name).replace(target)
    manifest.parent.mkdir(parents=True, exist_ok=True)
    manifest.write_text(json.dumps(hashes, sort_keys=True))
print(len(libs), "JNI libraries", hashlib.sha256(libs["libqemu-gzvm.so"]).hexdigest())

# Standalone binaries use versioned SONAMEs, unlike the JNI build.
asset = root / "app/src/main/assets/disk-tools.tar"
with tempfile.TemporaryDirectory() as tmp:
    tools = Path(tmp) / asset.name
    with tarfile.open(args.bundle) as src, tarfile.open(tools, "w") as dst:
        for entry in src:
            if entry.name == "qemu-gzvm/qemu-img" or re.fullmatch(r"qemu-gzvm/lib/lib[\w.+-]+", entry.name):
                if not entry.isfile():
                    raise SystemExit("Expected regular file " + entry.name)
                dst.addfile(entry, src.extractfile(entry))
        dst.getmember("qemu-gzvm/qemu-img")
    if args.apk:
        with zipfile.ZipFile(args.apk) as apk:
            assert apk.read("assets/" + asset.name) == tools.read_bytes()
    else:
        asset.write_bytes(tools.read_bytes())
