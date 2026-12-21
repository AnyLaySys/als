import org.json.*;
import sui.k.als.qemu.gzvm.AdvancedKt;
import java.util.*;

// Run against compileReleaseKotlin classes with org.json and Kotlin stdlib on the classpath.
public class AdvancedMatrix {
    public static void main(String[] argv) {
        String[] flags = {"-no-reboot",
            "-mem-prealloc",
            "-usb",
            "-no-user-config",
            "-nodefaults",
            "-name ALS36",
            "-uuid 12345678-1234-4567-89ab-123456789abc",
            "-boot menu=on",
            "-rtc base=utc",
            "-kernel /data/local/als/tmp/batch36/Image",
            "-append console=tty0",
            "-initrd /data/local/als/tmp/batch36/initrd",
            "-dtb /data/local/als/tmp/batch36/virt.dtb",
            "-k en-us",
            "-seed 123",
            "-msg timestamp=on",
            "-global virtio-blk-pci.event_idx=off",
            "-numa node,nodeid=0,cpus=0-1",
            "-overcommit mem-lock=off",
            "-watchdog-action reset"};
        for (String bad : List.of(
                "-overcommit mem-lock=on", "-overcommit mem-lock=on-fault",
                "-watchdog-action inject-nmi", "-global virtio-blk-pci.event_idx=on",
                "-global virtio-net-pci.mac=aa", "-global virtio-blk-pci.num-queues=4",
                "-global virtio-blk-pci.serial=A -global virtio-blk-pci.serial=B")) {
            JSONObject config = new JSONObject().put("extraArgs", new JSONArray(bad.split(" ")));
            try {
                AdvancedKt.extraArguments(config);
                throw new AssertionError("Accepted: " + bad);
            } catch (IllegalArgumentException expected) {
                // Rejected before launching the Android worker.
            }
        }
        int accepted=0, rejected=0;
        for (int mask=0; mask < (1<<flags.length); ++mask) {
            List<String> args=new ArrayList<>();
            for (int i=0; i<flags.length; ++i)
                if ((mask & (1<<i))!=0) Collections.addAll(args,flags[i].split(" "));
            boolean valid=(mask & (1<<9))!=0 || (mask & (7<<10))==0;
            JSONObject config=new JSONObject().put("cpuCores",2).put("extraArgs",new JSONArray(args));
            try {
                if (!AdvancedKt.extraArguments(config).equals(args) || !valid) throw new AssertionError(args);
                ++accepted;
            } catch (IllegalArgumentException e) {
                if (valid || !e.getMessage().contains("require -kernel")) throw new AssertionError(args.toString(),e);
                ++rejected;
            }
        }
        System.out.println("accepted="+accepted+" rejected="+rejected);
    }
}
