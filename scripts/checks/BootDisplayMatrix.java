import sui.k.als.qemu.vm.BootDisplay;

public class BootDisplayMatrix {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) {
        BootDisplay boot = new BootDisplay(1000);
        check(!boot.sample(1500, 0));
        check(!boot.sample(2000, 0));
        check(!boot.sample(2500, -1)); // no valid sample
        check(!boot.sample(3000, 0));
        check(!boot.sample(3500, 0));
        check(boot.sample(4000, 0));
        check(!boot.sample(4500, 1)); // never obscure text on black
        check(!boot.sample(5000, 200)); // firmware
        check(boot.active(5500));
        check(!boot.sample(6000, 0));
        check(!boot.sample(6500, 0));
        check(boot.sample(7000, 0));
        check(!boot.sample(7500, 9000)); // login
        check(!boot.active(8000));
        check(!boot.sample(8500, 0));
        check(!boot.sample(9000, 0));
        check(!boot.sample(9500, 0));
        boot = new BootDisplay(1000);
        check(!boot.active(999));
        check(!boot.active(91000));
        check(!boot.sample(91500, 0));
        boot.stop();
        check(!boot.active(1010));
        System.out.println("Windows boot display checks passed");
    }
}
