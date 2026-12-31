import java.util.*;
import sui.k.als.qemu.gzvm.CmdKt;
import sui.k.als.qemu.gzvm.NetworkUplink;
import sui.k.als.qemu.gzvm.DiskOptions;
import sui.k.als.qemu.gzvm.QemuGzvmConfig;

public class QueueMatrix {
    static List<String> config(int cpu, boolean io, boolean cd, List<String> paths, List<DiskOptions> disks) {
        var cfg = new QemuGzvmConfig("test", "", "", List.of("test.iso"), paths,
            cpu, 1536, 1360, 768, cd, true, io, false, List.of(), "", 10, 200, "", false, "", NetworkUplink.AUTO, List.of(), 1500, Map.of(),
            false, false, true, false, "none", 256, 0, false, false, disks, null, false, false, false);
        return Arrays.asList(CmdKt.toQemuGzvmArgs(cfg, 0, "test"));
    }

    static Set<String> ids(List<String> cmd) {
        var names = new HashSet<String>();
        for (String arg : cmd)
            if (arg.startsWith("iothread,id=") && !names.add(arg.substring(12))) throw new AssertionError(arg);
        return names;
    }

    static void checkMapping(List<String> cmd, String drive, int count) {
        String token = "\"drive\":\"" + drive + "\"";
        var mappings = cmd.stream().filter(a -> a.contains(token)).toList();
        if (mappings.size() != (count > 1 ? 1 : 0)) throw new AssertionError(cmd);
        if (count < 2) return;
        var arg = mappings.getFirst();
        if (!arg.contains("\"disable-legacy\":\"on\"") || !arg.contains("\"iothread-vq-mapping\""))
            throw new AssertionError(arg);
        var terms = new ArrayList<String>();
        for (int i = 0; i < count; ++i) {
            if (!ids(cmd).contains("io" + i)) throw new AssertionError(cmd);
            terms.add("{\"iothread\":\"io" + i + "\"}");
        }
        if (!arg.contains("[" + String.join(",", terms) + "]")) throw new AssertionError(arg);
    }

    public static void main(String[] args) {
        var win = new QemuGzvmConfig("test", "", "", List.of("setup.iso"), List.of("os.qcow2"),
            8, 2560, 1280, 800, true, true, true, false, List.of(), "", 10, 200, "", false, "",
            NetworkUplink.AUTO, List.of(), 1500, Map.of(), true, true, true, false, "virtio-gpu-kbase-pci",
            256, 0, true, false, List.of(new DiskOptions()), null, false, true, true);
        var winArgs = Arrays.asList(CmdKt.toQemuGzvmArgs(win, 0, "test"));
        var portrait = Arrays.asList(CmdKt.toQemuGzvmArgs(CmdKt.bootDisplayConfig(win, true), 0, "test"));
        if (!winArgs.contains("name=opt/als/ramfb-size,string=12800800")
            || !portrait.contains("name=opt/als/ramfb-size,string=08001280")
            || !portrait.contains("virtio-gpu-kbase-pci,xres=800,yres=1280,hostmem=256M,vectors=1,ramfb=on"))
            throw new AssertionError(portrait);
        if (!winArgs.contains("virtio-gpu-kbase-pci,xres=1280,yres=800,hostmem=256M,vectors=1,ramfb=on") || winArgs.stream().noneMatch(a -> a.contains("discard=off"))
            || winArgs.stream().filter(a -> a.startsWith("virtio-") && a.contains("vectors=1")).count() != 6
            || winArgs.stream().filter(a -> a.startsWith("virtio-blk-pci") && a.contains("num-queues=1")).count() != 2)
            throw new AssertionError(winArgs);
        int tests = 0;
        int host = Runtime.getRuntime().availableProcessors();
        if (new DiskOptions().getIoThreads() != 1) throw new AssertionError();
        for (boolean io : List.of(false, true))
        for (boolean cd : List.of(false, true))
        for (boolean scsi : List.of(false, true))
        for (int cpu : List.of(1, 3, 8))
        for (int threads : List.of(1, 2, 4))
        for (int queues : List.of(0, 1, 4, 8)) {
            var opt = new DiskOptions(scsi, false, "writeback", "auto", "auto", queues, 0, threads);
            var cmd = config(cpu, io, cd, List.of("test.img"), List.of(opt));
            int count = !io ? 0 : scsi ? 1 : Math.min(Math.min(threads, cpu), Math.min(queues == 0 ? host : queues, host));
            var names = ids(cmd);
            if (names.contains("io-cdrom") != (cd && io) || names.size() != count + (cd && io ? 1 : 0))
                throw new AssertionError(cmd);
            if ((count == 1) != cmd.stream().anyMatch(a -> a.contains(",iothread=io0,"))) throw new AssertionError(cmd);
            if ((cd && io) != cmd.stream().anyMatch(a -> a.contains(",iothread=io-cdrom,"))) throw new AssertionError(cmd);
            checkMapping(cmd, "dr0", count);
            tests++;
        }
        var multi = new DiskOptions(false, false, "none", "auto", "auto", 8, 0, 4);
        var single = new DiskOptions();
        var cmd = config(8, true, true, List.of("a.img", "", "b.img", "c.img"), List.of(single, multi, multi, single));
        if (ids(cmd).size() != Math.min(host, 4) + 1) throw new AssertionError(cmd);
        checkMapping(cmd, "dr0", 1);
        checkMapping(cmd, "dr1", Math.min(host, 4));
        checkMapping(cmd, "dr2", 1);
        System.out.println("PASS " + (tests + 1));
    }
}
