package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.JSON;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ServiceLogsTest {
    static final Instant NOW = Instant.parse("2026-12-20T09:00:00Z");

    private static ServiceLogs query(ObjectNode params) {
        return ServiceLogs.query(params, "container", NOW);
    }

    private static ObjectNode read(ServiceLogs q, String s, boolean fast) throws Exception {
        return q.read(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)), fast);
    }

    private static ServiceLogs next(ObjectNode page) {
        return query(JSON.createObjectNode().set("window", page.get("older")));
    }

    @Test
    void liveAndCustomBoundaries() {
        var p = JSON.createObjectNode();
        var latest = query(p);
        assertNull(latest.since());
        assertFalse(latest.args(true).contains("--since"));
        assertEquals(NOW.minusSeconds(300), query(p.put("minutes", 5)).since());
        var custom =
                query(
                        p.put("minutes", 0)
                                .put("from", "2026-12-19T08:00:00+08:00")
                                .put("to", "2026-12-19T08:00:00+08:00"));
        assertEquals(Instant.parse("2026-12-19T00:00:00Z"), custom.since());
        assertEquals(custom.since().plusSeconds(1).minusNanos(1), custom.until());
        assertFalse(custom.args(false).contains("--tail"));
        assertThrows(
                ReleaseServer.Failure.class, () -> query(p.put("to", "2026-12-19T07:59:59+08:00")));
        assertThrows(ReleaseServer.Failure.class, () -> query(p.put("to", "bad")));
        assertThrows(ReleaseServer.Failure.class, () -> query(p.removeAll().put("minutes", 15)));
    }

    @Test
    void exactRowsAndEmpty() throws Exception {
        for (int n : new int[] {0, 1, 499, 500, 501, 1000}) {
            var page = read(query(JSON.createObjectNode()), "\n".repeat(n), true);
            assertEquals(Math.min(n, 500), page.path("lineCount").asInt());
            assertEquals(n > 500, page.has("older"));
        }
    }

    @Test
    void frozenWindowAndDuplicates() throws Exception {
        String tail = "  相同内容\r\n".repeat(500) + "end";
        String raw = "older\n".repeat(1600) + tail;
        var page = read(query(JSON.createObjectNode()), raw.substring(1100 * 6), true);
        assertEquals("  相同内容\r\n".repeat(499) + "end", page.path("text").asText());
        StringBuilder out = new StringBuilder(page.path("text").asText());
        int count = 1;
        while (page.has("older")) {
            var q = next(page);
            assertEquals(NOW, q.until());
            page = read(q, raw, false);
            assertTrue(++count <= 5);
            assertEquals(
                    page,
                    read(
                            query(JSON.createObjectNode().set("window", page.get("window"))),
                            raw,
                            false));
            out.insert(0, page.path("text").asText());
        }
        assertEquals(raw, out.toString());
        assertEquals(5, count);
    }

    @Test
    void onlyIndividualOversizeLinesAreSplit() throws Exception {
        String raw = "行\n".repeat(4) + "长🙂".repeat(680000) + "\nend\n";
        var page = read(query(JSON.createObjectNode()), raw, true);
        StringBuilder out = new StringBuilder(page.path("text").asText());
        while (page.has("older")) {
            page = read(next(page), raw, false);
            String t = page.path("text").asText();
            assertFalse(t.isEmpty());
            assertTrue(t.getBytes(StandardCharsets.UTF_8).length <= ServiceLogs.MAX_BYTES);
            out.insert(0, t);
        }
        assertEquals(raw, out.toString());
    }

    @Test
    void changedSourceDoesNotMixPages() throws Exception {
        String s = "abc\n".repeat(1001);
        var first = read(query(JSON.createObjectNode()), s, true);
        var q = next(first);
        assertEquals(
                409,
                assertThrows(
                                ReleaseServer.Failure.class,
                                () -> read(q, s.replace("abc", "xyz"), false))
                        .status);
        var second = read(q, s, false);
        assertThrows(ReleaseServer.Failure.class, () -> read(next(second), s.substring(4), false));
        var req = JSON.createObjectNode();
        req.set("window", first.get("older"));
        assertThrows(
                ReleaseServer.Failure.class, () -> ServiceLogs.query(req, "new-container", NOW));
    }
}
