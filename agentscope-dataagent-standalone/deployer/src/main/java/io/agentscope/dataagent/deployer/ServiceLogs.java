package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.ReleaseServer.Failure;
import static io.agentscope.dataagent.deployer.Settings.JSON;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

// Docker applies --tail before --until. Only the live view uses that shortcut.
// Count raw bytes from a frozen end time so identical lines and timestamps remain distinct.
record ServiceLogs(
        String container, Instant since, Instant until, long skip, long size, String anchor) {
    static final int ROWS = 500;
    static final int MAX_BYTES = 2 << 20;
    private static final int SAMPLE = 128;
    private static final String CHANGED = "容器或日志已变化，请刷新后重新查询";

    private static Failure invalid() {
        return new Failure(422, "请检查服务日志的起止时间和翻页参数");
    }

    static ServiceLogs query(ObjectNode in, String container, Instant now) {
        try {
            if (in.hasNonNull("window")) {
                var w = in.path("window");
                if (!container.equals(w.path("container").asText()))
                    throw new Failure(409, CHANGED);
                Instant start =
                        w.hasNonNull("since") ? Instant.parse(w.path("since").asText()) : null;
                Instant end = Instant.parse(w.path("until").asText());
                long skip = w.path("skip").asLong(-1), size = w.path("size").asLong(-1);
                String anchor = w.path("anchor").asText();
                if (end.isAfter(now)
                        || end.isBefore(Instant.EPOCH)
                        || start != null && (start.isAfter(end) || start.isBefore(Instant.EPOCH))
                        || skip < 0
                        || size < 0
                        || skip > (size == 0 ? MAX_BYTES : size)
                        || skip > 0 && !anchor.matches("[a-f0-9]{64}")) throw invalid();
                return new ServiceLogs(container, start, end, skip, size, anchor);
            }
            int minutes = in.path("minutes").asInt(0);
            if (!Set.of(0, 5, 30, 60).contains(minutes)) throw invalid();
            Instant start = minutes == 0 ? null : now.minusSeconds(minutes * 60L), end = now;
            if (in.hasNonNull("from") || in.hasNonNull("to")) {
                start = Instant.parse(in.path("from").asText());
                Instant last = Instant.parse(in.path("to").asText());
                if (minutes != 0
                        || start.isAfter(last)
                        || start.isBefore(Instant.EPOCH)
                        || start.isAfter(now)) throw invalid();
                // The picker includes the entire final second.
                Instant through = last.plusSeconds(1).minusNanos(1);
                if (through.isBefore(now)) end = through;
            }
            return new ServiceLogs(container, start, end, 0, 0, "");
        } catch (DateTimeException ex) {
            throw invalid();
        }
    }

    List<String> args(boolean fast) {
        var args = new ArrayList<>(List.of("logs", "--until", until.toString()));
        if (since != null) Collections.addAll(args, "--since", since.toString());
        if (fast) Collections.addAll(args, "--tail", Integer.toString(ROWS * 2 + 1));
        args.add(container);
        return args;
    }

    private ObjectNode cursor(long offset, long length, String fingerprint) {
        var node =
                JSON.createObjectNode()
                        .put("container", container)
                        .put("until", until.toString())
                        .put("skip", offset)
                        .put("size", length)
                        .put("anchor", fingerprint);
        if (since != null) node.put("since", since.toString());
        return node;
    }

    private static String digest(byte[] bytes, int offset, int length) {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            md.update(bytes, offset, Math.min(SAMPLE, length));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Keep at most a page plus the boundary sample. On the first backward step the
    // total size isn't known yet, so also retain the previous page until EOF.
    ObjectNode read(InputStream input, boolean fast) throws IOException {
        int overlap = (int) (size == 0 ? skip : Math.min(skip, SAMPLE));
        int capacity = MAX_BYTES + overlap + 1;
        byte[] ring = new byte[capacity], chunk = new byte[16384];
        long total = 0, keep = size == 0 ? Long.MAX_VALUE : size - skip + overlap;
        int pos = 0;
        for (int n; (n = input.read(chunk)) != -1; ) {
            int take = (int) Math.max(0, Math.min(n, keep - total));
            int first = Math.min(take, capacity - pos);
            System.arraycopy(chunk, 0, ring, pos, first);
            System.arraycopy(chunk, first, ring, 0, take - first);
            pos = (pos + take) % capacity;
            total += n;
        }
        if (total < skip || size > 0 && size != total) throw new Failure(409, CHANGED);
        int retained = (int) Math.min(capacity, Math.min(total, keep));
        byte[] bytes = new byte[retained];
        int split = retained == capacity ? capacity - pos : 0;
        System.arraycopy(ring, pos, bytes, 0, split);
        System.arraycopy(ring, 0, bytes, split, retained - split);
        int end = retained - overlap;
        if (skip > 0 && !digest(bytes, end, overlap).equals(anchor))
            throw new Failure(409, CHANGED);
        int start = end, rows = 0;
        while (start > 0 && end - start < MAX_BYTES) {
            if (bytes[start - 1] == '\n' && start < end) {
                if (++rows == ROWS) break;
            }
            start--;
        }
        if (start < end && (start == 0 || bytes[start - 1] != '\n')) {
            // Prefer whole lines. Only split a line if it exceeds the response budget.
            int boundary = start;
            if (start > 0) while (boundary < end && bytes[boundary - 1] != '\n') boundary++;
            if (boundary < end) start = boundary;
            else while (start < end && (bytes[start] & 0xc0) == 0x80) start++;
        }
        int length = end - start;
        int lines = length == 0 ? 0 : 1;
        for (int i = start; i < end - 1; i++) if (bytes[i] == '\n') lines++;
        long known = fast ? 0 : total;
        var out =
                JSON.createObjectNode()
                        .put("available", true)
                        .put("text", new String(bytes, start, length, StandardCharsets.UTF_8))
                        .put("lineCount", lines);
        out.set("window", cursor(skip, known, anchor));
        if (total > skip + length)
            out.set("older", cursor(skip + length, known, digest(bytes, start, length + overlap)));
        return out;
    }
}
