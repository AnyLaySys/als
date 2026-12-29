import java.nio.file.*;
import java.util.*;
import sui.k.als.LogRetention;
class RetentionMatrix {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("als-retention");
        try {
            var ids = new ArrayList<String>();
            for (int i=0;i<5;i++) {
                var id = UUID.randomUUID().toString();
                ids.add(id);
                var dir = Files.createDirectories(root.resolve("vm").resolve(id));
                if (i!=3) Files.writeString(dir.resolve("run.json"),"{\"started\":1}");
                if (i==1) Files.createFile(dir.resolve("pin"));
                if (i==3) dir.toFile().setLastModified(1);
                if (i==4) Files.writeString(dir.resolve("run.json"),"{\"started\":"+System.currentTimeMillis()+"}");
            }
            var removed=LogRetention.INSTANCE.prune(root.toFile(),Set.of(ids.get(2)),System.currentTimeMillis(),null);
            if (!Set.copyOf(removed).equals(Set.of(ids.get(0),ids.get(3)))) throw new AssertionError(removed);
            var orphan = UUID.randomUUID().toString();
            var dir = Files.createDirectories(root.resolve("deleted").resolve(orphan));
            long now = System.currentTimeMillis();
            Files.writeString(dir.resolve("run.json"), "{\"started\":" + (now - 172800000L) + "}");
            var result = LogRetention.INSTANCE.prune(root.toFile(), Set.of(ids.get(2)), now, Set.of("vm"));
            if (!result.equals(List.of(orphan)) || Files.exists(dir.getParent())) throw new AssertionError(result);
            System.out.println("Retention: stale, orphan, pinned, running and recent passed");
        } finally {
            try(var walk=Files.walk(root)) {
                for(var f:walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
            }
        }
    }
}
