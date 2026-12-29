import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.io.*;
import sui.k.als.*;

class GuestMatrix {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    static void put(byte[] data, int offset, String text) {
        System.arraycopy(text.getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,data,offset,text.length());
    }
    public static void main(String[] args) throws Exception {
        var main = Path.of("app/src/main");
        var studio = Files.readString(main.resolve("java/sui/k/als/Studio.kt"));
        for (String os : List.of("Windows","Linux","EndeavourOS","PopOS","Armbian","OpenWrt",
                "PostmarketOS","Oracle","Deepin","Zorin","Raspbian","ChromeOS")) {
            String name = "os_" + os.toLowerCase(Locale.ROOT);
            check(studio.contains("\"" + os + "\" to (R.drawable." + name + " "));
            check(Files.size(main.resolve("res/drawable/"+name+".xml")) < 1024);
            byte[] iso = new byte[65*512];
            iso[32768]=1;
            put(iso,32769,"CD001");
            put(iso,32808,os.equals("PopOS") ? "Pop!_OS" : os);
            check(GuestKt.identifyBoot(new ByteArrayInputStream(iso)).equals(os));
        }
        check(GuestKt.guestFallback("",true,false).equals("Windows"));
        check(GuestKt.guestFallback("Ubuntu",true,false).equals("Ubuntu"));
        check(GuestKt.guestFallback("",false,true).equals("Linux"));
        var head = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        put(head.array(),512,"EFI PART");
        head.putLong(584,2).putInt(592,2).putInt(596,128);
        head.putLong(1152,0x11d2f81fc12a7328L).putLong(1160,0x3bc93ec9a0004bbaL)
            .putLong(1184,32768).putLong(1192,442367);
        var vbr = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        put(vbr.array(),82,"FAT32");
        vbr.putShort(11,(short)512).put(13,(byte)4).putShort(14,(short)6622).put(16,(byte)2)
            .putInt(36,785).putInt(44,2);
        byte[] root=new byte[512], efi=new byte[512];
        put(root,0,"EFI        "); root[11]=16; root[26]=3;
        put(efi,0,"."); put(efi,32,".."); put(efi,96,"BOOT       "); efi[107]=16;
        put(efi,160,"MICROS~1   "); efi[171]=16;
        var sectors=Map.of(0L,head.array(),32768L,vbr.array(),40960L,root,40964L,efi);
        check(BootProbeKt.probeBoot((sector,n)->sectors.get(sector)).equals("Windows"));
        System.out.println("12 badges, volume IDs, fallbacks and offset ESP passed");
    }
}
