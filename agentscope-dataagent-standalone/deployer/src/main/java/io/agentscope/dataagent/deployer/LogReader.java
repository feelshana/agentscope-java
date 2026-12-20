package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.Pattern;

record LogReader(Settings cfg, Host host) {
    static final int PAGE = 256 << 10;
    private static final Map<String, String> FILES =
            Map.of(
                    "question",
                    "LLM.log",
                    "modeling",
                    "LLM-modeling.log",
                    "timing",
                    "execution-timing.log",
                    "sql",
                    "sql-window-gate.log");
    private static final String JOB = "[0-9a-f]{12}\\.[a-zA-Z0-9]{6}";
    static final String STARTUP_LOG = "startup-failed.log";

    static String batchDir(String id) {
        if (id.matches(ID)) return "logs/releases/web-" + id + "/";
        if (id.matches(Journal.SSH)) return "logs/releases/" + id + "/";
        throw new ReleaseServer.Failure(400, "任务编号无效");
    }

    private static int boundary(byte[] bytes, int length) {
        int start = 0;
        while (start < length && (bytes[start] & 0xc0) == 0x80) start++;
        return start;
    }

    private static ObjectNode page(Path base, String relative, ObjectNode in) throws IOException {
        Path path = Host.regular(base, relative);
        var meta = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        try (var channel =
                FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long end = channel.size();
            // A recreated file can inherit the original creation time on Windows.
            // Only files longer than one page can issue a cursor, so appends leave this prefix
            // stable.
            var prefix = ByteBuffer.allocate((int) Math.min(256, end));
            while (prefix.hasRemaining())
                if (channel.read(prefix) < 0) throw new ReleaseServer.Failure(409, "日志已变化，请刷新到最新");
            String key =
                    UUID.nameUUIDFromBytes(
                                    (relative
                                                    + ":"
                                                    + meta.fileKey()
                                                    + ":"
                                                    + meta.creationTime()
                                                    + ":"
                                                    + HexFormat.of().formatHex(prefix.array()))
                                            .getBytes(StandardCharsets.UTF_8))
                            .toString();
            if (in.hasNonNull("before")) {
                long before = in.path("before").asLong(-1);
                if (!key.equals(in.path("fileKey").asText()) || before <= 0 || before > end)
                    throw new ReleaseServer.Failure(409, "日志已轮换或截断，请刷新到最新");
                end = before;
            }
            int size = (int) Math.min(PAGE, end);
            long offset = end - size;
            channel.position(offset);
            var buffer = ByteBuffer.allocate(size);
            while (buffer.hasRemaining())
                if (channel.read(buffer) < 0) throw new ReleaseServer.Failure(409, "日志已变化，请刷新到最新");
            var bytes = buffer.array();
            int start = offset > 0 ? boundary(bytes, size) : 0;
            return JSON.createObjectNode()
                    .put("available", true)
                    .put("fileKey", key)
                    .put("before", offset + start)
                    .put("text", new String(bytes, start, size - start, StandardCharsets.UTF_8));
        }
    }

    private String job(String dir) throws IOException {
        String prefix = cfg.Build() + "/jobs/";
        String record = Host.env(cfg.Base(), dir + "build-result.env").getOrDefault("record", "");
        if (record.matches(Pattern.quote(prefix) + JOB + "/build-result\\.txt"))
            return record.substring(prefix.length(), record.lastIndexOf('/'));
        String marker = "构建记录：" + prefix;
        return page(cfg.Base(), dir + "deploy.log", JSON.createObjectNode())
                .path("text")
                .asText()
                .lines()
                .filter(l -> l.startsWith(marker))
                .map(l -> l.substring(marker.length()))
                .filter(j -> j.matches(JOB))
                .findFirst()
                .orElseThrow(IOException::new);
    }

    ObjectNode read(ObjectNode in) throws Exception {
        String stream = in.path("stream").asText();
        if (stream.equals("app")) return host.serviceLogs(in);
        try {
            if (FILES.containsKey(stream)) return page(cfg.Base(), "logs/" + FILES.get(stream), in);
            String dir = batchDir(in.path("id").asText());
            return switch (stream) {
                case "deploy" -> page(cfg.Base(), dir + "deploy.log", in);
                case "startup" -> page(cfg.Base(), dir + STARTUP_LOG, in);
                case "build", "image-build", "image-check" ->
                        page(cfg.Build(), "jobs/" + job(dir) + "/" + stream + ".log", in);
                default -> throw new ReleaseServer.Failure(400, "日志类型无效");
            };
        } catch (IOException ex) {
            return JSON.createObjectNode().put("available", false).put("text", "").put("before", 0);
        }
    }
}
