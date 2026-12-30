import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import sui.k.als.qemu.gzvm.MediaLocksKt;

class MediaLockMatrix {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        if (args.length > 1) {
            try (RandomAccessFile f = new RandomAccessFile(dir.resolve("b").toFile(), "rw");
                 FileLock lock = f.getChannel().lock()) {
                System.out.println("ready");
                Thread.sleep(Long.parseLong(args[1]));
            }
            return;
        }
        for (int hold : new int[]{300, 10000}) {
            Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),"MediaLockMatrix",args[0],Integer.toString(hold))
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                if (!"ready".equals(p.inputReader().readLine())) throw new AssertionError();
                try {
                    var locks = MediaLocksKt.acquireMediaLocks(dir.toFile(),Map.of("a",false,"b",true));
                    try {
                        if (hold!=300 || locks.size()!=2 || !locks.get(0).isShared() || locks.get(1).isShared())
                            throw new AssertionError();
                    } finally {
                        for (var lock : locks) lock.channel().close();
                    }
                } catch (IllegalStateException err) {
                    if (hold==300 || !"Disk in use: b".equals(err.getMessage())) throw err;
                }
                try (RandomAccessFile f = new RandomAccessFile(dir.resolve("a").toFile(),"rw");
                     FileLock probe = f.getChannel().tryLock()) {
                    if (probe==null) throw new AssertionError("leaked lock");
                }
            } finally { p.destroyForcibly().waitFor(); }
        }
        System.out.println("Transient and persistent media lock cases passed");
    }
}
