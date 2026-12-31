#!/bin/bash
# Runs the compiled argument builder on the JVM without loading QEMU or opening devices.
set -eu
cd "$(dirname "$0")/../.."
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
classes=app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes
stdlib=$(find "$HOME"/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib -name 'kotlin-stdlib-[0-9]*.jar' | sort -V | tail -1)
cat > "$temp/Build.java" <<'JAVA'
package android.os;
public class Build { public static String DEVICE, SOC_MODEL; }
JAVA
cat > "$temp/DisplayCheck.java" <<'JAVA'
import java.util.*;
import sui.k.als.qemu.gzvm.*;
public class DisplayCheck {
    public static void main(String[] args) {
        String mali="virtio-gpu-kbase-pci", gl="virtio-gpu-gl-pci";
        if (!CfgKt.resolveDisplay(mali,true,10).equals("ramfb")
                || !CfgKt.resolveDisplay("off",true,10).equals("off")
                || !CfgKt.resolveDisplay(mali,false,10).equals(mali)) throw new AssertionError("migration");
        for (boolean windows: List.of(false,true))
        for (String device: List.of("OP60EDL1", "op60edl1", "other"))
        for (String requested: List.of(mali, gl, "ramfb", "off"))
        for (int size: List.of(256,512,1024))
        for (int vram: List.of(0, 1024, 4096)) {
            android.os.Build.DEVICE=device;
            android.os.Build.SOC_MODEL=device.equals("other") ? "MT6989" : " mt6991 ";
            var cfg = new QemuGzvmConfig("test","","",List.of(),List.of(),4,3072,1200,2600,
                 false,false,false,false,List.of(),"",10,200,"",false,"",NetworkUplink.AUTO,List.of(),1500,Map.of(),
                 false,true,true,false,requested,size,vram,false,false,List.of(),null,false,false,windows);
            var cmd = Arrays.asList(CmdKt.toQemuGzvmArgs(cfg,0,"config"));
            String code = device.equals("other") ? "MT6989" : "MT6991";
            int fw = cmd.indexOf("-fw_cfg");
            if (windows != (fw >= 0) || (windows && !cmd.get(fw+1).equals("name=opt/als/soc,string="+code)))
                throw new AssertionError(cmd);
            String actual = windows && requested.equals(gl) ? "ramfb" : requested;
            String expected = actual.startsWith("virtio-") ? actual+",xres=1200,yres=2600" : actual;
            if (actual.equals(mali)) {
                expected+=",hostmem="+size+"M";
                if (windows) expected+=",vectors=1";
                if (vram > 0) expected+=",vram="+vram+"M";
            }
            if (!(actual.equals("off") ? cmd.contains("none") : cmd.contains(expected))
                || (actual.equals(mali) && cmd.toString().contains(gl))
                || (!actual.equals(mali) && cmd.toString().contains("kbase"))
                || !cmd.contains("3072M") || !cmd.contains(windows ? "virtio-keyboard-pci,vectors=1" : "virtio-keyboard-pci")
                || cmd.contains("virtio-tablet-pci") || !cfg.getDisplayDevice().equals(requested)
                || cfg.getKbaseHostMemMiB()!=size || cfg.getKbaseVramMiB()!=vram) throw new AssertionError(cmd);
        }
        System.out.println("216 offline GZVM display cases passed");
    }
}
JAVA
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
jdk=$(dirname "$(readlink -f "$(command -v javac)")")
javac -proc:none -d "$temp" -cp "$classes:$stdlib" "$temp"/*.java scripts/checks/MediaLockMatrix.java scripts/checks/ServiceMatrix.java scripts/checks/PointerMatrix.java
"$jdk/java" -cp "$temp:$classes:$stdlib" DisplayCheck
"$jdk/java" -cp "$temp:$classes:$stdlib" MediaLockMatrix "$temp"
"$jdk/java" -cp "$temp:$classes:$stdlib" ServiceMatrix
"$jdk/java" -cp "$temp:$classes:$stdlib" PointerMatrix
