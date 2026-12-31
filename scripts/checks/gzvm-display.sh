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
    public static void main(String[] args) throws Exception {
        var root = new java.io.File(args[0]);
        for (int i=0;i<8;i++) {
            var dir = new java.io.File(root,"cpu"+i+"/cpufreq");
            if (!dir.mkdirs()) throw new AssertionError();
            var path = new java.io.File(dir,"cpuinfo_max_freq").toPath();
            java.nio.file.Files.writeString(path,i<4?"2400000\n":i<7?"3300000":"3730000");
        }
        if (CmdKt.bootMaxMHz(4,root)!=2400 || CmdKt.bootMaxMHz(7,root)!=3300
            || CmdKt.bootMaxMHz(8,root)!=3730 || CmdKt.bootMaxMHz(9,root)!=null)
            throw new AssertionError("boot policies");
        java.nio.file.Files.writeString(root.toPath().resolve("cpu3/cpufreq/cpuinfo_max_freq"),"invalid");
        if (CmdKt.bootMaxMHz(8,root)!=null) throw new AssertionError("partial policy");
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
            if (!cmd.get(cmd.indexOf("-smp")+1).equals(windows ? "4,sockets=1,cores=4,threads=1" : "4"))
                throw new AssertionError(cmd);
            String code = device.equals("other") ? "MT6989" : "MT6991";
            int fw = cmd.indexOf("-fw_cfg");
            if (windows != (fw >= 0) || (windows && !cmd.get(fw+1).equals("name=opt/als/soc,string="+code)))
                throw new AssertionError(cmd);
            String actual = windows && requested.equals(gl) ? "ramfb" : requested;
            boolean nativeBoot = windows && actual.equals(mali);
            var landscape = CmdKt.bootDisplayConfig(cfg, false);
            var portrait = CmdKt.bootDisplayConfig(landscape, true);
            if (landscape.getWidth() != (nativeBoot ? 2600 : 1200)
                || landscape.getHeight() != (nativeBoot ? 1200 : 2600)
                || portrait.getWidth()!=1200 || portrait.getHeight()!=2600
                || cfg.getWidth()!=1200 || cfg.getHeight()!=2600) throw new AssertionError("rotation");
            var bootArgs = Arrays.asList(CmdKt.toQemuGzvmArgs(landscape,0,"test"));
            if (nativeBoot != bootArgs.contains("name=opt/als/ramfb-size,string=26001200")
                || cmd.stream().anyMatch(a -> a.contains("opt/als/ramfb-size"))) throw new AssertionError(bootArgs);
            String expected = actual.startsWith("virtio-") ? actual+",xres=1200,yres=2600" : actual;
            if (actual.equals(mali)) {
                expected+=",hostmem="+size+"M";
                if (windows) expected+=",vectors=1,ramfb=on";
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
javac -proc:none -d "$temp" -cp "$classes:$stdlib" "$temp"/*.java scripts/checks/MediaLockMatrix.java scripts/checks/ServiceMatrix.java scripts/checks/PointerMatrix.java scripts/checks/BootDisplayMatrix.java
"$jdk/java" -cp "$temp:$classes:$stdlib" DisplayCheck "$temp"
"$jdk/java" -cp "$temp:$classes:$stdlib" MediaLockMatrix "$temp"
"$jdk/java" -cp "$temp:$classes:$stdlib" ServiceMatrix
"$jdk/java" -cp "$temp:$classes:$stdlib" PointerMatrix
"$jdk/java" -cp "$temp:$classes:$stdlib" BootDisplayMatrix
python3 scripts/checks/test-vcpu-clock.py
