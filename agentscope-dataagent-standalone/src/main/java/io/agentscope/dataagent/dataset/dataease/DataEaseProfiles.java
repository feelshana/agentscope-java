package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Chart;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseFilterRules.Values;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Checks datasets in the background while people are still choosing: rows, date range and number
 * of values per category, each read through DataEase's own chart query with the user's login. One
 * query takes seconds, so results are kept for ten minutes, per user because rows people may see
 * differ.
 */
final class DataEaseProfiles {
    private static final Duration KEEP = Duration.ofMinutes(10);
    private static final int CATEGORY_FIELDS = 5;
    private static final int DATE_FIELDS = 3;
    private static final int VALUES = 500;
    private static final int ALIKE = 50;
    static final String ROWS = "记录数*";

    /** Runs a DataEase call as a platform user. */
    interface AsUser {
        <T> T run(String userId, Supplier<T> action);
    }

    private final DataEaseClient client;
    private final DataEaseCanvasBuilder builder;
    private final DataEaseDashboardRenderer renderer;
    private final AsUser asUser;
    private final Clock clock;
    private final ThreadPoolExecutor pool;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<String, Live> live = new ConcurrentHashMap<>();

    DataEaseProfiles(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            ObjectMapper json,
            AsUser asUser,
            Clock clock) {
        this.client = client;
        this.builder = builder;
        this.renderer = new DataEaseDashboardRenderer(json, clock);
        this.asUser = asUser;
        this.clock = clock;
        int threads = Math.max(1, client.properties().getProfileConcurrency());
        this.pool =
                new ThreadPoolExecutor(
                        threads,
                        threads,
                        30,
                        TimeUnit.SECONDS,
                        new PriorityBlockingQueue<>(),
                        r -> {
                            Thread t = new Thread(r, "dataease-profile");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
    }

    /** What matters most for an outline is asked first, whichever dataset it belongs to. */
    private enum Rank {
        /** Opening an outline waits for the fields of all its datasets, and for nothing else. */
        FIELDS,
        SAMPLE,
        ROWS_AND_LATEST,
        CATEGORIES,
        EARLIEST
    }

    private record Job(Rank rank, long number, Runnable work) implements Runnable, Comparable<Job> {
        @Override
        public void run() {
            work.run();
        }

        @Override
        public int compareTo(Job o) {
            int byRank = rank.compareTo(o.rank);
            return byRank != 0 ? byRank : Long.compare(number, o.number);
        }
    }

    private <T> CompletableFuture<T> submit(Rank rank, String userId, Supplier<T> query) {
        CompletableFuture<T> out = new CompletableFuture<>();
        Duration limit = Duration.ofSeconds(client.properties().getProfileTimeoutSeconds());
        // Fields and the sample decide what is asked next, so they get the usual patience.
        Supplier<T> timed =
                rank.compareTo(Rank.SAMPLE) <= 0 ? query : () -> client.within(limit, query);
        pool.execute(
                new Job(
                        rank,
                        sequence.incrementAndGet(),
                        () -> {
                            try {
                                out.complete(asUser.run(userId, timed));
                            } catch (Throwable e) {
                                out.completeExceptionally(e);
                            }
                        }));
        return out;
    }

    /** A check under way: answers fill in as DataEase gives them. */
    private final class Live {
        final Instant started = clock.instant();
        final String userId;
        final DataEaseDashboardService.DatasetRef ref;
        final CompletableFuture<JsonNode> fields;
        final CompletableFuture<JsonNode> preview;
        final CompletableFuture<Void> done;
        volatile Long rows;
        volatile Instant awaited;
        final Map<String, String> latest = new ConcurrentHashMap<>();
        final Map<String, String> earliest = new ConcurrentHashMap<>();
        final Map<String, Boolean> monthly = new ConcurrentHashMap<>();
        final Map<String, Integer> categories = new ConcurrentHashMap<>();
        final Map<String, Long> blanks = new ConcurrentHashMap<>();
        final Map<String, CompletableFuture<Values.Found>> values = new ConcurrentHashMap<>();

        Live(String userId, DataEaseDashboardService.DatasetRef ref) {
            this.userId = userId;
            this.ref = ref;
            fields = submit(Rank.FIELDS, userId, () -> client.chartFields(ref.id()));
            preview =
                    submit(Rank.SAMPLE, userId, () -> client.previewData(ref.id()))
                            .exceptionally(e -> null);
            done =
                    fields.thenCombine(preview, this::ask)
                            .thenCompose(Function.identity())
                            .exceptionally(e -> null);
        }

        private CompletableFuture<Void> ask(JsonNode f, JsonNode sample) {
            DataEaseCanvasBuilder.Source source =
                    new DataEaseCanvasBuilder.Source(ref.id(), ref.name(), f);
            Measure count = new Measure(ROWS, "count", null);
            List<CompletableFuture<?>> all = new ArrayList<>();
            if (DataEaseCanvasBuilder.fieldsByName(f).containsKey(ROWS))
                all.add(
                        submit(
                                        Rank.ROWS_AND_LATEST,
                                        userId,
                                        () ->
                                                read(
                                                        source,
                                                        chart(
                                                                "indicator",
                                                                List.of(),
                                                                count,
                                                                null,
                                                                null)))
                                .thenAccept(r -> rows = number(r)));
            else return CompletableFuture.completedFuture(null);
            for (String date : dates(f).stream().limit(DATE_FIELDS).toList()) {
                all.add(
                        submit(
                                        Rank.ROWS_AND_LATEST,
                                        userId,
                                        () -> read(source, days(date, count, "desc")))
                                .thenAccept(
                                        r -> {
                                            List<String> d = daysOf(r);
                                            if (d.isEmpty()) return;
                                            latest.put(date, d.get(0));
                                            monthly.put(
                                                    date,
                                                    d.size() > 1
                                                            && d.stream()
                                                                    .allMatch(
                                                                            x ->
                                                                                    x.endsWith(
                                                                                            "-01")));
                                        }));
                all.add(
                        submit(Rank.EARLIEST, userId, () -> read(source, days(date, count, "asc")))
                                .thenAccept(
                                        r -> {
                                            List<String> d = daysOf(r);
                                            if (!d.isEmpty()) earliest.put(date, d.get(0));
                                        }));
            }
            for (String category :
                    categoryFields(f, sample).stream().limit(CATEGORY_FIELDS).toList())
                all.add(
                        submit(
                                        Rank.CATEGORIES,
                                        userId,
                                        () ->
                                                read(
                                                        source,
                                                        chart(
                                                                "bar",
                                                                List.of(category),
                                                                count,
                                                                new Sort(ROWS, "desc"),
                                                                DataEaseDatasetProfile.MANY)))
                                .thenAccept(
                                        r -> {
                                            blanks.put(category, blank(r));
                                            categories.put(category, r.size());
                                            if (r.size() < DataEaseDatasetProfile.MANY)
                                                values.put(
                                                        category,
                                                        CompletableFuture.completedFuture(
                                                                new Values.Found(texts(r), true)));
                                        }));
            // One query that fails or times out leaves its answer unknown, nothing more.
            return CompletableFuture.allOf(
                    all.stream()
                            .map(q -> q.handle((v, e) -> null))
                            .toArray(CompletableFuture[]::new));
        }

        /** Reads a field's values once; a reading that failed is tried again. */
        Values.Found values(String field) {
            if (!countable()) return null;
            CompletableFuture<Values.Found> found =
                    values.compute(
                            field,
                            (k, had) ->
                                    had != null && !had.isCompletedExceptionally()
                                            ? had
                                            : ask(field, List.of(), VALUES)
                                                    .thenApply(
                                                            r ->
                                                                    new Values.Found(
                                                                            texts(r),
                                                                            r.size() < VALUES)));
            return answer(found);
        }

        List<String> like(String field, String text) {
            if (!countable()) return null;
            return answer(
                    ask(field, List.of(new Filter(field, "contains", List.of(text))), ALIKE)
                            .thenApply(DataEaseProfiles::texts));
        }

        List<String> top(String field, Measure by, List<Filter> filter, int count) {
            // Two more than asked for: a group without a name cannot be picked by its name.
            return answer(
                    ask(field, by, filter, count + 2)
                            .thenApply(r -> texts(r).stream().limit(count).toList()));
        }

        private boolean countable() {
            return DataEaseCanvasBuilder.fieldsByName(fields()).containsKey(ROWS);
        }

        /** People wait for this one, so it goes before the checks still queued. */
        private CompletableFuture<List<List<Object>>> ask(
                String field, List<Filter> filter, int limit) {
            return ask(field, new Measure(ROWS, "count", null), filter, limit);
        }

        private CompletableFuture<List<List<Object>>> ask(
                String field, Measure by, List<Filter> filter, int limit) {
            var source = new DataEaseCanvasBuilder.Source(ref.id(), ref.name(), fields());
            Chart chart =
                    new Chart(
                            "bar",
                            "取值",
                            List.of(field),
                            List.of(by),
                            new Sort(by.field(), "desc"),
                            limit,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            filter);
            return submit(Rank.FIELDS, userId, () -> read(source, chart));
        }

        DataEaseDatasetProfile snapshot() {
            JsonNode f = fields();
            List<DataEaseDatasetProfile.DateField> dates = new ArrayList<>();
            for (String d : dates(f))
                dates.add(
                        new DataEaseDatasetProfile.DateField(
                                d,
                                DataEaseFieldRules.dateRole(d),
                                earliest.get(d),
                                latest.get(d),
                                monthly.getOrDefault(d, false)));
            JsonNode sample = preview.isDone() ? preview.join() : null;
            // Answers arrive in any order; the most telling field still comes first.
            Map<String, Integer> counted = new LinkedHashMap<>();
            List<String> sparse = new ArrayList<>();
            Long all = rows;
            for (String name : categoryFields(f, sample)) {
                if (!categories.containsKey(name)) continue;
                if (all != null && blanks.getOrDefault(name, 0L) * 2 > all) sparse.add(name);
                else counted.put(name, categories.get(name));
            }
            // A ranking led by "no value" tells little, so these are the last to be picked.
            for (String name : sparse) counted.put(name, categories.get(name));
            return new DataEaseDatasetProfile(
                    ref.id(),
                    ref.name(),
                    done.isDone(),
                    rows,
                    dates,
                    textDates(f, sample),
                    counted,
                    sparse);
        }

        JsonNode fields() {
            try {
                return fields.join();
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof DatasetException cause) throw cause;
                throw e;
            }
        }
    }

    // ---- what is asked ----

    private static Chart chart(
            String type, List<String> dimensions, Measure measure, Sort sort, Integer limit) {
        return new Chart(
                type,
                "体检",
                dimensions,
                List.of(measure),
                sort,
                limit,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static Chart days(String date, Measure count, String order) {
        return new Chart(
                "bar",
                "体检",
                List.of(date),
                List.of(count),
                new Sort(date, order),
                3,
                null,
                null,
                "day",
                null,
                null,
                null);
    }

    private List<List<Object>> read(DataEaseCanvasBuilder.Source source, Chart chart) {
        JsonNode view =
                builder.draw(
                                chart,
                                source,
                                DataEaseCanvasBuilder.fieldsByName(source.fields()),
                                "0")
                        .view();
        Map<String, Object> out =
                renderer.chart(view, client::chartData, renderer.request(view, null, null, null));
        if (out.get("error") != null) throw new DatasetException(out.get("error").toString(), 502);
        @SuppressWarnings("unchecked")
        List<List<Object>> rows = (List<List<Object>>) out.get("rows");
        return rows;
    }

    private static List<String> texts(List<List<Object>> rows) {
        return rows.stream()
                .map(r -> r.isEmpty() || r.get(0) == null ? "" : r.get(0).toString())
                .filter(v -> !v.isBlank())
                .distinct()
                .toList();
    }

    private static <T> T answer(CompletableFuture<T> query) {
        try {
            return query.join();
        } catch (java.util.concurrent.CompletionException e) {
            return null;
        }
    }

    private static Long number(List<List<Object>> rows) {
        if (rows.isEmpty() || rows.get(0).isEmpty()) return null;
        Object v = rows.get(0).get(rows.get(0).size() - 1);
        if (v instanceof Number n) return n.longValue();
        try {
            return v == null ? null : new java.math.BigDecimal(v.toString()).longValue();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Rows without a value for the category they were counted by. */
    private static long blank(List<List<Object>> rows) {
        long out = 0;
        for (List<Object> r : rows) {
            if (r.isEmpty() || r.get(0) != null && !r.get(0).toString().isBlank()) continue;
            Long n = number(List.of(r.subList(1, r.size())));
            if (n != null) out += n;
        }
        return out;
    }

    private static List<String> daysOf(List<List<Object>> rows) {
        List<String> out = new ArrayList<>();
        for (List<Object> r : rows) {
            Object v = r.isEmpty() ? null : r.get(0);
            String day = v == null ? "" : v.toString().replace('/', '-');
            if (day.length() >= 10 && DataEaseDateLink.day(day.substring(0, 10)) != null)
                out.add(day.substring(0, 10));
        }
        return out;
    }

    // ---- which fields ----

    /** Date fields: when it happened, then when it was created, then when it was loaded. */
    static List<String> dates(JsonNode fields) {
        List<String> out = new ArrayList<>();
        for (JsonNode f : fields.path("dimensionList"))
            if (f.path("deType").asInt() == 1) out.add(f.path("name").asText());
        out.sort(Comparator.comparing(DataEaseFieldRules::dateRole));
        return out;
    }

    /**
     * Fields worth grouping by, most telling first: few values in the sample, then many; ids,
     * dates, weekdays and long texts are left out.
     */
    static List<String> categoryFields(JsonNode fields, JsonNode preview) {
        record Candidate(String name, int order) {}
        List<Candidate> out = new ArrayList<>();
        for (Map<String, Object> f : DataEaseDatasetProfiler.fields(fields, preview)) {
            String name = String.valueOf(f.get("name"));
            if (!"维度".equals(f.get("role"))
                    || "日期".equals(f.get("type"))
                    || DataEaseFieldRules.identifier(name)
                    || DataEaseFieldRules.weekday(name)
                    || f.get("长文本") != null) continue;
            int distinct = f.get("样本不同值") instanceof Integer n ? n : -1;
            int order = distinct >= 2 && distinct <= 20 ? 0 : distinct > 20 || distinct < 0 ? 1 : 2;
            // Rankings of people come last: they single out persons.
            out.add(new Candidate(name, DataEaseFieldRules.person(name) ? 3 : order));
        }
        out.sort(Comparator.comparingInt(Candidate::order));
        return out.stream().map(Candidate::name).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> textDates(JsonNode fields, JsonNode preview) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> f : DataEaseDatasetProfiler.fields(fields, preview))
            if ("文本".equals(f.get("type"))
                    && f.get("样例") instanceof List<?> examples
                    && !examples.isEmpty()
                    && ((List<String>) examples)
                            .stream()
                                    .allMatch(
                                            e ->
                                                    DataEaseFieldRules.dateText(
                                                            String.valueOf(f.get("name")), e)))
                out.add(String.valueOf(f.get("name")));
        return out;
    }

    // ---- used by the outline ----

    private Live live(String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        String key = owner + "|" + ref.id();
        Instant now = clock.instant();
        return live.compute(
                key,
                (k, had) -> {
                    boolean usable =
                            had != null
                                    && had.started.plus(KEEP).isAfter(now)
                                    && !had.fields.isCompletedExceptionally();
                    if (usable) return had;
                    if (live.size() > 500)
                        live.values().removeIf(l -> !l.started.plus(KEEP).isAfter(now));
                    return new Live(userId, ref);
                });
    }

    /** Starts a check, or finds the one under way; what is known so far comes back at once. */
    DataEaseDatasetProfile profile(
            String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        return live(owner, userId, ref).snapshot();
    }

    /** What the dataset's fields hold, read when somebody asks. */
    Values values(String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        return new Values() {
            @Override
            public Found of(String field) {
                return live(owner, userId, ref).values(field);
            }

            @Override
            public List<String> like(String field, String text) {
                return live(owner, userId, ref).like(field, text);
            }

            @Override
            public List<String> top(String field, Measure by, List<Filter> filter, int count) {
                return live(owner, userId, ref).top(field, by, filter, count);
            }
        };
    }

    /** All values of a field if the check has seen them; asks nothing. */
    List<String> seen(
            String owner, String userId, DataEaseDashboardService.DatasetRef ref, String field) {
        var found = live(owner, userId, ref).values.get(field);
        Values.Found all = found == null || !found.isDone() ? null : answer(found);
        return all == null || !all.complete() ? null : all.values();
    }

    JsonNode fields(String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        return live(owner, userId, ref).fields();
    }

    /** Fields and preview sample, waiting for both; the sample is null when it cannot be read. */
    DataEaseDashboardService.Sampled sampled(
            String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        Live l = live(owner, userId, ref);
        return new DataEaseDashboardService.Sampled(l.fields(), l.preview.join());
    }

    /** The preview sample, null when it is not there (yet). */
    JsonNode preview(String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        Live l = live(owner, userId, ref);
        return l.preview.isDone() ? l.preview.join() : null;
    }

    /**
     * Starts every check, then waits until all are done or the time is up. The time counts from
     * the first wait for a dataset, so asking again does not wait all over again.
     */
    void await(
            String owner,
            String userId,
            Collection<DataEaseDashboardService.DatasetRef> refs,
            Duration limit) {
        Instant now = clock.instant();
        Instant until = now;
        List<CompletableFuture<Void>> all = new ArrayList<>();
        for (DataEaseDashboardService.DatasetRef ref : refs) {
            Live l = live(owner, userId, ref);
            if (l.awaited == null) l.awaited = now;
            Instant end = l.awaited.plus(limit);
            if (l.done.isDone() || !end.isAfter(now)) continue;
            all.add(l.done);
            if (end.isAfter(until)) until = end;
        }
        if (all.isEmpty()) return;
        try {
            CompletableFuture.allOf(all.toArray(CompletableFuture[]::new))
                    .get(Duration.between(now, until).toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.TimeoutException
                | java.util.concurrent.ExecutionException e) {
            // Whatever has not answered stays unknown.
        }
    }
}
