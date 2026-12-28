import sui.k.als.qemu.vm.VmWindowKt;

class VmWindowMatrix {
    public static void main(String[] args) {
        for (String manufacturer : new String[] {"OnePlus", "OPPO", "realme", "other"}) {
            for (int flags = 0; flags < 16; flags++) {
                boolean active = (flags & 1) != 0;
                boolean kbase = (flags & 2) != 0;
                boolean supported = (flags & 4) != 0;
                boolean controls = (flags & 8) != 0;
                boolean actual = VmWindowKt.autoVmWindow(manufacturer, active, kbase, supported, controls);
                if (actual != (!manufacturer.equals("other") && flags == 7))
                    throw new AssertionError(manufacturer + " flags=" + flags);
            }
        }
        for (int[] size : new int[][]{{1200,2600},{2800,1272},{4096,512},{1,3000},{1080,1080}}) {
            int width=VmWindowKt.vmWindowRatio(size[0], size[1]);
            if (width < 420 || width > 2380) throw new AssertionError(width);
            if (size[0]==1200 && width!=462) throw new AssertionError(width);
        }
        System.out.println("VM window policy 64 cases and 5 aspect ratios passed");
    }
}
