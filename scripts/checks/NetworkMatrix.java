import sui.k.als.qemu.gzvm.NetworkUplink;
import sui.k.als.qemu.gzvm.QemuGzvmConfig;
import java.util.List;
import sui.k.als.qemu.gzvm.NetworkProfiles;
import java.util.Map;
import sui.k.als.qemu.gzvm.NetworkProfile;

// Run with JDK 25, compileDebugKotlin classes and Kotlin stdlib on the classpath.
public class NetworkMatrix {
    private static int cases;

    private static void check(boolean valid, String base, int start, int end, String dns) {
        try {
            var link = new NetworkProfile("id", "LAN", List.of("nat", "host"), 1500,
                    base, start, end, dns, Map.of(2222, 22), false, NetworkUplink.DIRECT);
            if (!valid) throw new AssertionError("Unexpectedly accepted " + link);
            var prefix = base.substring(0, base.lastIndexOf('.') + 1);
            int octet = Integer.parseInt(base.substring(prefix.length()));
            if (!link.getRanges().equals(List.of(base, prefix + (octet + 1)))) {
                throw new AssertionError(link.getRanges());
            }
        } catch (IllegalArgumentException e) {
            if (valid) throw e;
        }
        cases++;
    }

    public static void main(String[] args) {
        check(true, "192.168.0", 2, 254, "");
        check(true, "10.2.18", 20, 120, "1.1.1.1, 8.8.8.8");
        check(true, "172.31.249", 250, 254, "223.5.5.5");
        check(false, "172.32.0", 10, 20, "");
        check(false, "192.168.250", 2, 200, "");
        check(false, "192.168.1", 1, 200, "");
        check(false, "192.168.1", 25, 20, "");
        check(false, "10.0.1", 10, 255, "");
        for (String dns : List.of("127.0.0.1", "1.1.1.256", "a.b.c.d", "0.0.0.0",
                "1.1.1.1,2.2.2.2,3.3.3.3,4.4.4.4")) {
            check(false, "10.0.2", 10, 200, dns);
        }
        // Explicit display size keeps this JVM test independent of Android's display service.
        var cfg = new QemuGzvmConfig("test", "", "", List.of(), List.of(), 2, 1024,
                1280, 720, false, true, false, true, List.of(), "", 10, 200, "", false,
                "", NetworkUplink.AUTO, List.of("nat"), 1500, Map.of(), false, false,
                true, false, "none", 256, 0, false, false, List.of(), null, false, true, false);
        var store = NetworkProfiles.INSTANCE;
        var builtin = new NetworkProfile("default", "NAT", List.of("nat"), 1500, "10.0.2",
                10, 200, "", Map.of(), true, NetworkUplink.AUTO);
        var other = new NetworkProfile("second", "LAN", List.of("nat"), 1500, "10.0.3",
                10, 200, "", Map.of(), true, NetworkUplink.AUTO);
        var bound = store.bind(List.of(builtin, other), cfg, "config");
        if (!bound.getNetworkId().equals("default")) throw new AssertionError();
        for (List<NetworkProfile> remaining : List.of(store.without(List.of(builtin, other), builtin), store.without(List.of(builtin), builtin))) {
            var detached = store.bind(remaining, bound, "config");
            if (detached.getNetwork() || !detached.getNetworkId().isEmpty() ||
                !detached.getNetPrefix().isEmpty() || !detached.getTcpForwards().isEmpty())
                throw new AssertionError("Removed network still attached");
            if (store.bind(List.of(other), detached, "config").getNetwork()) throw new AssertionError();
            cases++;
        }
        if (store.bind(List.of(), cfg, "config").getNetwork() ||
            !store.bind(List.of(other), cfg, "config").getNetworkId().equals("second"))
            throw new AssertionError("Empty or replacement default");
        for (var mode : NetworkUplink.values()) {
            for (boolean switched : List.of(false, true)) {
                var link = new NetworkProfile("net", "Test", List.of("nat"), 1500, "10.0.2",
                        10, 200, "", Map.of(), switched, mode);
                cfg = link.bind(cfg);
                if (cfg.getUplink() != mode || cfg.getUserSwitch() != switched)
                    throw new AssertionError("Stale uplink " + cfg.getUplink());
                cases++;
            }
        }
        System.out.println(cases + " network checks passed");
    }
}
