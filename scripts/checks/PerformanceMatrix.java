import java.io.*;
import java.lang.invoke.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import sui.k.als.ResourcesKt;

// JDK 25. Run against the Debug classes. All media are temporary local files.
public class PerformanceMatrix {
    static int checks;
    static void check(boolean ok) {
        if (!ok) throw new AssertionError("case " + (checks + 1));
        checks++;
    }

    static void media(Path dir) throws IOException {
        var names = new ArrayList<String>();
        for (int i = 0; i < 130; i++) {
            Path p = dir.resolve("test ':" + i + " $value.img");
            if (i != 63) Files.write(p, new byte[i]);
            names.add(p.toString());
        }
        names.add("relative");
        names.add("/tmp/bad\npath");
        var calls = new AtomicInteger();
        var stats = ResourcesKt.mediaStats(names, cmd -> {
            calls.incrementAndGet();
            try {
                var p = new ProcessBuilder("sh", "-c", cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                var rows = new String(p.getInputStream().readAllBytes());
                if (p.waitFor() != 0) throw new AssertionError("stat");
                return rows;
            } catch (Exception e) { throw new AssertionError(e); }
        });
        check(calls.get() == 3);
        check(stats.size() == 129);
        for (int i = 0; i < 130; i++) {
            var row = stats.get(names.get(i));
            check(i == 63 ? row == null : row != null && Integer.parseInt(row.getFirst().split(":")[2]) == i);
        }
        check(ResourcesKt.mediaStats(List.of("/tmp/missing"), cmd -> { throw new IllegalStateException(); }).isEmpty());
        System.out.println("130 disk paths, 1 missing, 3 shell invocations, identities matched");
    }

    static void logs(Path dir) throws Throwable {
        var lookup = MethodHandles.lookup();
        Class<?> monitor = Class.forName("sui.k.als.MonitorKt");
        Class<?> event = Class.forName("sui.k.als.Event");
        Class<?> result = Class.forName("sui.k.als.SearchResult");
        var methods = MethodHandles.privateLookupIn(monitor, lookup);
        var make = MethodHandles.privateLookupIn(event, lookup).findConstructor(event,
            MethodType.methodType(void.class, String.class, String.class, String.class, String.class, long.class));
        var filter = methods.findStatic(monitor, "filterLog", MethodType.methodType(result, List.class, String.class, int.class, String.class, String.class, long.class));
        var copy = methods.findStatic(monitor, "copyLog", MethodType.methodType(String.class, List.class));
        var tail = methods.findStatic(monitor, "tail", MethodType.methodType(List.class, File.class, int.class));
        var access = MethodHandles.privateLookupIn(result, lookup);
        var events = access.findVirtual(result, "getEvents", MethodType.methodType(List.class));
        var first = access.findVirtual(result, "getFirstError", MethodType.methodType(int.class));
        var truncated = access.findVirtual(result, "getTruncated", MethodType.methodType(boolean.class));
        List<Object> rows = new ArrayList<>();
        for (int i = 0; i < 50000; i++)
            rows.add(make.invoke(i % 2 == 0 ? "10:11:12" : "11:11:12", i % 2 == 0 ? "I" : "E", "VM", "Log #" + i, (long)i));
        Object all = filter.invoke(rows, "", 0, "", "", 0L);
        check(((List<?>)events.invoke(all)).size() == 50000 && (int)first.invoke(all) == 1 && (boolean)truncated.invoke(all));
        String text = (String)copy.invoke(rows);
        check(text.length() == 200000 && text.startsWith(rows.get(0) + "\n" + rows.get(1)));
        Object selected = filter.invoke(rows, "lOg", 2, "11:00", "11:12", 49997L);
        check(events.invoke(selected).equals(List.of(rows.get(49999))) && (int)first.invoke(selected) == 0 && !(boolean)truncated.invoke(selected));
        check(copy.invoke(List.of()).equals(""));
        Path file = Files.writeString(dir.resolve("log"), "abc\nline 1\nline 2\n");
        check(tail.invoke(file.toFile(), 16).equals(List.of("line 1", "line 2")));
        System.out.println("50000 log events, time/level/query/clear filters, clipboard limit and partial tail passed");
    }

    public static void main(String[] args) throws Throwable {
        Path dir = Files.createTempDirectory("als-perf-");
        try {
            media(dir);
            logs(dir);
            System.out.println(checks + " performance regression checks passed");
        } finally {
            try (var entries = Files.list(dir)) {
                for (Path entry : entries.toList()) Files.delete(entry);
            }
            Files.delete(dir);
        }
    }
}
