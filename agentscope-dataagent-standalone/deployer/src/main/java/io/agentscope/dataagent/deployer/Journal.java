package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.time.format.*;
import java.util.*;

final class Journal {
    static final String SSH = "[0-9]{8}T[0-9]{6}\\.[A-Za-z0-9]{6}";
    private final Settings cfg;
    private final Path file;
    private final List<ObjectNode> entries = new ArrayList<>();

    Journal(Settings cfg) throws IOException {
        this.cfg = cfg;
        file = cfg.State().resolve("history.json");
        if (Files.exists(file)) {
            if (Files.size(file) > 10 << 20 || Files.isSymbolicLink(file))
                throw new IOException("Invalid history");
            Collections.addAll(entries, JSON.readValue(file.toFile(), ObjectNode[].class));
            for (var t : entries)
                if (running(t)) t.put("Result", "INTERRUPTED").put("End", Instant.now().toString());
            save();
        }
    }

    private static boolean running(ObjectNode t) {
        return "RUNNING".equals(t.path("Result").asText());
    }

    private void save() throws IOException {
        Instant cutoff = Instant.now().minus(Duration.ofDays(90));
        entries.removeIf(
                t -> !running(t) && Instant.parse(t.path("End").asText()).isBefore(cutoff));
        if (entries.size() > 500) entries.subList(500, entries.size()).clear();
        byte[] data = JSON.writeValueAsBytes(entries);
        if (data.length > 10 << 20) throw new IOException("History overflow");
        Path temp = Files.createTempFile(cfg.State(), "history-", ".next");
        try {
            Files.write(temp, data, StandardOpenOption.SYNC, StandardOpenOption.WRITE);
            Files.move(
                    temp,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    synchronized ObjectNode find(String id) {
        for (var t : entries) if (id.equals(t.path("ID").asText())) return t.deepCopy();
        return null;
    }

    synchronized void start(ObjectNode t) throws IOException {
        entries.add(0, t.deepCopy());
        try {
            save();
        } catch (IOException e) {
            entries.remove(0);
            throw e;
        }
    }

    synchronized void finish(ObjectNode t) throws IOException {
        entries.set(0, t.deepCopy());
        save();
    }

    private static void phase(ObjectNode t, Map<String, String> status) {
        String phase = status.getOrDefault("phase", "");
        if (phase.matches("[a-z-]{1,32}")) t.put("Phase", phase);
    }

    Map<String, String> update(ObjectNode t) {
        var fields =
                Host.env(cfg.Base(), "logs/releases/web-" + t.path("ID").asText() + "/status.env");
        phase(t, fields);
        return fields;
    }

    synchronized ObjectNode latest() {
        if (entries.isEmpty()) return null;
        var t = entries.get(0).deepCopy();
        if (running(t)) update(t);
        return withStartupLog(t);
    }

    // Check only displayed records. The batch can expire before the history entry.
    private ObjectNode withStartupLog(ObjectNode t) {
        if (t.path("Result").asText().matches("FAILED|ORIGINAL_HEALTHY|UNKNOWN|INTERRUPTED")) {
            try {
                String dir = LogReader.batchDir(t.path("ID").asText());
                Host.regular(cfg.Base(), dir + LogReader.STARTUP_LOG);
                t.put("HasStartupLog", true);
            } catch (IOException | ReleaseServer.Failure ignored) {
                // No candidate logs for build failures, preflight rejections or expired files.
            }
        }
        return t;
    }

    private static ObjectNode ssh(String name) {
        String start =
                LocalDateTime.parse(
                                name.substring(0, 15),
                                DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss")
                                        .withResolverStyle(ResolverStyle.STRICT))
                        .toInstant(ZoneOffset.UTC)
                        .toString();
        return JSON.createObjectNode()
                .put("ID", name)
                .put("User", "SSH")
                .put("Action", "DEPLOY")
                .put("Start", start);
    }

    synchronized ObjectNode current(Host.App app) {
        var r = Host.small(cfg.Build(), "current-release").split("\\s+");
        if (r.length == 3
                && r[0].equals(app.Image())
                && r[1].equals(app.Revision())
                && r[2].matches(SSH)) {
            try {
                var t = ssh(r[2]);
                return t.put("Branch", MAIN)
                        .put("Revision", app.Revision())
                        .put("Result", "SUCCESS")
                        .put("End", t.path("Start").asText());
            } catch (DateTimeException ignored) {
                /* Fall back to web history. */
            }
        }
        for (var t : entries)
            if (app.Image().equals(t.path("After").asText())
                    && "SUCCESS".equals(t.path("Result").asText())
                    && !"RESTART".equals(t.path("Action").asText())) return t.deepCopy();
        return null;
    }

    ObjectNode list(ObjectNode in) throws IOException {
        int page = in.path("page").asInt();
        if (page < 0 || page > 50) throw new ReleaseServer.Failure(400, "页码无效");
        String filter = in.path("level").asText();
        var all = new ArrayList<ObjectNode>();
        synchronized (this) {
            var last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
            if (last != null
                    && !running(last)
                    && Instant.parse(last.path("End").asText())
                            .isBefore(Instant.now().minus(Duration.ofDays(90)))) save();
            for (var t : entries) all.add(t.deepCopy());
        }
        if (!all.isEmpty() && running(all.get(0))) update(all.get(0));
        Path releases = cfg.Base().resolve("logs/releases");
        if (Files.isDirectory(releases, LinkOption.NOFOLLOW_LINKS)) {
            try (var dirs = Files.list(releases)) {
                for (String name :
                        dirs.map(p -> p.getFileName().toString())
                                .filter(n -> n.matches(SSH))
                                .sorted(Comparator.reverseOrder())
                                .limit(500)
                                .toList()) {
                    var fields = Host.env(cfg.Base(), "logs/releases/" + name + "/status.env");
                    String result = fields.getOrDefault("status", ""),
                            sha = fields.getOrDefault("source", "");
                    if (!result.matches("SUCCESS|SKIPPED|FAILED|RUNNING")) continue;
                    try {
                        var t = ssh(name).put("Result", result);
                        phase(t, fields);
                        if (sha.matches(SHA)) t.put("Revision", sha);
                        all.add(t);
                    } catch (DateTimeException ignored) {
                        /* Not a release timestamp. */
                    }
                }
            }
        }
        if (!filter.isEmpty()) all.removeIf(t -> !filter.equals(t.path("Result").asText()));
        all.sort(
                Comparator.comparing(
                        t -> Instant.parse(t.path("Start").asText()), Comparator.reverseOrder()));
        var output = JSON.createObjectNode().put("more", all.size() > (page + 1) * 20);
        var items = all.stream().skip(page * 20L).limit(20).map(this::withStartupLog).toList();
        output.set("items", JSON.valueToTree(items));
        return output;
    }
}
