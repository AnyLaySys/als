import java.util.*;
import sui.k.als.qemu.gzvm.*;
import static sui.k.als.qemu.gzvm.EditorPolicyKt.*;

class EditorMatrix {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        check(editorSection(null).isEmpty());
        check(!finishOnly("", null));
        for (String key : List.of("storage", "boot", "network", "display", "audio", "advanced")) {
            check(finishOnly(key, null));
            check(!finishOnly(editorSection(key), key));
        }
        check(mediaName("", "/images/test.arm.qcow2").equals("test.arm"));
        check(mediaName(" ", "/os/setup.iso").equals("setup"));
        check(mediaName("custom", "/os/setup.iso").equals("custom"));
        check(mediaName("", "Image").equals("Image"));
        check(mediaName("", "a".repeat(60) + ".img").length() == 48);
        var vm = new QemuGzvmConfig("", "", "", List.of(), List.of("a", "b"),
            4, 2048, 1280, 800, false, false, true, false, List.of(), "", 10, 200, "", false, "",
            NetworkUplink.AUTO, List.of(), 1500, Map.of(), true, true, true, false, "ramfb", 256, 0,
            false, false, List.of(), null, false, true, false);
        var disk = primaryMedia(vm, false, "os.img");
        check(disk.getDisk() && disk.getDiskPaths().equals(List.of("os.img", "b")));
        var iso = primaryMedia(disk, true, "boot.iso");
        check(iso.getCdrom() && iso.getIsoPaths().equals(List.of("boot.iso")));
        check(iso.getDiskPaths().equals(disk.getDiskPaths()));
        System.out.println("Editor checks passed");
    }
}
