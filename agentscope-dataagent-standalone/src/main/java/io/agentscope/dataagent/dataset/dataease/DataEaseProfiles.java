package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the fields and a sample of datasets in the background while people are still choosing.
 * Nothing here counts a dataset: the sample is DataEase's own first hundred rows, and what a field
 * holds is only looked up when somebody asks, among the last thirty days and without counting.
 * One read takes seconds, so results are kept for ten minutes, per user because rows people may
 * see differ.
 */
final class DataEaseProfiles {
    private static final Duration KEEP = Duration.ofMinutes(10);

    /** Days within which the values of a field are looked up. */
    private static final String RECENT = "30";

    private static final int VALUES = 500;

    private static final Pattern ZERO = Pattern.compile("0+(\\.0+)?");
    private static final Pattern SHARE = Pattern.compile("-?\\d+(\\.\\d+)?\\s*[%％]");
    private static final Pattern MIDNIGHT =
            Pattern.compile("\\d{4}[-/]\\d{2}[-/]\\d{2}([ T]00:00(:00(\\.0+)?)?)?");

    /** With fewer rows, different numbers in all of them say nothing. */
    private static final int NUMBERED = 5;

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
        /** Datasets somebody may only be scrolling past. */
        LIST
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
        pool.execute(
                new Job(
                        rank,
                        sequence.incrementAndGet(),
                        () -> {
                            try {
                                out.complete(asUser.run(userId, query));
                            } catch (Throwable e) {
                                out.completeExceptionally(e);
                            }
                        }));
        return out;
    }

    /** A dataset being read: answers fill in as DataEase gives them. */
    private final class Live {
        final Instant started = clock.instant();
        final String userId;
        final DataEaseDashboardService.DatasetRef ref;
        final CompletableFuture<JsonNode> fields;
        final CompletableFuture<JsonNode> preview;
        final CompletableFuture<Void> done;
        volatile Instant awaited;
        final Map<String, CompletableFuture<List<String>>> recent = new ConcurrentHashMap<>();

        Live(
                String userId,
                DataEaseDashboardService.DatasetRef ref,
                CompletableFuture<JsonNode> fields) {
            this.userId = userId;
            this.ref = ref;
            this.fields = fields;
            preview =
                    submit(Rank.SAMPLE, userId, () -> client.previewData(ref.id()))
                            .exceptionally(e -> null);
            // A read that fails leaves its answer unknown, nothing more.
            done = CompletableFuture.allOf(fields, preview).exceptionally(e -> null);
        }

        /**
         * What a field holds: the values of the last thirty days, then those of the sample. Without
         * a date to go by there are only the latter, as anything else would read the whole dataset.
         */
        List<String> values(String field) {
            List<String> sampled = sampled(field);
            List<String> now = recent(field);
            if (now == null) return sampled.isEmpty() ? null : sampled;
            // The common ones first, as far as the sample tells.
            Set<String> out = new LinkedHashSet<>(sampled);
            out.retainAll(Set.copyOf(now));
            out.addAll(now);
            out.addAll(sampled);
            return List.copyOf(out);
        }

        /** Reads a field's recent values once; a reading that failed is tried again. */
        private List<String> recent(String field) {
            if (dates(fields()).isEmpty()) return null;
            return answer(recently(field));
        }

        /** Recent values that contain a text; null when nobody can say. */
        List<String> like(String field, String text) {
            if (dates(fields()).isEmpty()) return null;
            return answer(
                    lookUp(field, List.of(new Filter(field, "contains", List.of(text))), ALIKE));
        }

        /**
         * The different values of a field within the last thirty days: a summary table with its
         * numbers taken away groups the rows and counts nothing.
         */
        private CompletableFuture<List<String>> lookUp(
                String field, List<Filter> filter, int limit) {
            JsonNode f = fields();
            if (!DataEaseCanvasBuilder.fieldsByName(f).containsKey(ROWS))
                return CompletableFuture.failedFuture(new DatasetException("没有可以分组的数据", 400));
            List<Filter> all = new ArrayList<>(filter);
            all.add(new Filter(dates(f).get(0), DataEaseChartFilter.RECENT, List.of(RECENT)));
            Chart chart =
                    new Chart(
                            "table-normal",
                            "取值",
                            List.of(field),
                            List.of(new Measure(ROWS, "count", null)),
                            new Sort(field, "asc"),
                            limit,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            all);
            var source = new DataEaseCanvasBuilder.Source(ref.id(), ref.name(), f);
            Duration most = Duration.ofSeconds(client.properties().getProfileTimeoutSeconds());
            // People wait for this one, so it goes before the samples still queued.
            return submit(
                    Rank.FIELDS,
                    userId,
                    () -> client.within(most, () -> texts(read(source, chart, false))));
        }

        /** The sample's values of a field, most frequent first. */
        List<String> sampled(String field) {
            Map<String, Integer> times = new LinkedHashMap<>();
            for (String v : DataEaseDatasetProfiler.values(sample(), field))
                times.merge(v, 1, Integer::sum);
            return times.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .map(Map.Entry::getKey)
                    .toList();
        }

        /** Categories of one value in the sample that are looked up, as the sample is only a part. */
        private static final int ALONE = 3;

        /**
         * Asks ahead what the last thirty days hold, for a dataset that charts are about to be made
         * of: whether there is anything, and whether a category really has one value only.
         */
        void prepare() {
            done.thenRun(
                    () -> {
                        if (fields.isCompletedExceptionally() || dates(fields()).isEmpty()) return;
                        recently(dates(fields()).get(0));
                        int asked = 0;
                        for (String f : categoryFields(fields(), sample()))
                            if (asked < ALONE
                                    && !DataEaseFieldRules.person(f)
                                    && sampled(f).size() == 1) {
                                recently(f);
                                asked++;
                            }
                    });
        }

        private CompletableFuture<List<String>> recently(String field) {
            return recent.compute(
                    field,
                    (k, had) ->
                            had != null && !had.isCompletedExceptionally()
                                    ? had
                                    : lookUp(field, List.of(), VALUES));
        }

        /** How the numbers are to be reckoned, as far as it is known by now; waits for nothing. */
        private DataEaseDatasetProfile.Hints hints(JsonNode f, JsonNode sample, boolean summed) {
            if (DataEaseDatasetProfiler.rows(sample) == 0) return DataEaseDatasetProfile.Hints.NONE;
            List<String> blank = new ArrayList<>();
            List<String> shares = new ArrayList<>();
            List<String> tallies = new ArrayList<>();
            List<String> fractions = new ArrayList<>();
            boolean totals = summed || totals(f, sample);
            DataEaseCanvasBuilder.fieldsByName(f)
                    .forEach(
                            (name, field) -> {
                                if (!DataEaseDatasetProfiler.shown(sample, name)) return;
                                List<String> v = DataEaseDatasetProfiler.values(sample, name);
                                boolean group = "d".equals(field.path("groupType").asText());
                                // An account that is always 0 is one nobody filled in.
                                if (v.isEmpty()
                                        || DataEaseFieldRules.identifier(name)
                                                && v.stream().allMatch(ZERO.asMatchPredicate()))
                                    blank.add(name);
                                else if (group && v.stream().allMatch(SHARE.asMatchPredicate()))
                                    shares.add(name);
                                else if (!group
                                        && DataEaseFieldRules.ratio(name)
                                        && DataEaseFormats.fractions(v)) fractions.add(name);
                                else if (!group
                                        && totals
                                        && !field.path("agg").asBoolean(false)
                                        && DataEaseFieldRules.tally(name)) tallies.add(name);
                            });
            Map<String, String> single = new LinkedHashMap<>();
            boolean idle = false;
            for (Map.Entry<String, CompletableFuture<List<String>>> e : recent.entrySet()) {
                if (!e.getValue().isDone() || e.getValue().isCompletedExceptionally()) continue;
                List<String> lately = e.getValue().join();
                if (e.getKey().equals(dates(f).get(0))) idle = lately.isEmpty();
                else if (lately.size() == 1 && lately.containsAll(sampled(e.getKey())))
                    single.put(e.getKey(), lately.get(0));
            }
            return new DataEaseDatasetProfile.Hints(
                    blank, shares, tallies, single, idle, fractions);
        }

        /**
         * Whether the rows are totals of a day rather than things that happened one by one: their
         * date has no time of day, and nothing numbers the rows.
         */
        private static boolean totals(JsonNode fields, JsonNode sample) {
            List<String> dates = dates(fields);
            if (dates.isEmpty()) return false;
            List<String> days = DataEaseDatasetProfiler.values(sample, dates.get(0));
            if (days.isEmpty() || !days.stream().allMatch(MIDNIGHT.asMatchPredicate()))
                return false;
            int rows = DataEaseDatasetProfiler.rows(sample);
            for (String name : DataEaseCanvasBuilder.fieldsByName(fields).keySet())
                if (rows >= NUMBERED
                        && DataEaseFieldRules.identifier(name)
                        && Set.copyOf(DataEaseDatasetProfiler.values(sample, name)).size() == rows)
                    return false;
            return true;
        }

        private JsonNode sample() {
            return preview.isDone() ? preview.join() : null;
        }

        /** The groups a chart of the user's would put first, by the chart's own query. */
        List<String> top(String field, Measure by, List<Filter> filter, int count) {
            var source = new DataEaseCanvasBuilder.Source(ref.id(), ref.name(), fields());
            Chart chart =
                    new Chart(
                            "bar",
                            "取值",
                            List.of(field),
                            List.of(by),
                            new Sort(by.field(), "desc"),
                            // Two more than asked for: a group without a name cannot be picked.
                            count + 2,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            filter);
            return answer(
                    submit(
                            Rank.FIELDS,
                            userId,
                            () -> texts(read(source, chart, true)).stream().limit(count).toList()));
        }

        DataEaseDatasetProfile snapshot() {
            JsonNode f = fields();
            JsonNode sample = sample();
            List<DataEaseDatasetProfile.DateField> dates = new ArrayList<>();
            for (String d : dates(f))
                dates.add(
                        new DataEaseDatasetProfile.DateField(
                                d,
                                DataEaseFieldRules.dateRole(d),
                                monthly(d, DataEaseDatasetProfiler.values(sample, d))));
            int rows = DataEaseDatasetProfiler.rows(sample);
            Map<String, Integer> held = new LinkedHashMap<>();
            List<String> sparse = new ArrayList<>();
            boolean summarized = false;
            for (String name : categoryFields(f, sample)) {
                List<String> values = DataEaseDatasetProfiler.values(sample, name);
                // A field the sample does not show is one nobody knows anything about.
                if (rows == 0 || !DataEaseDatasetProfiler.shown(sample, name)) continue;
                if (values.size() * 2 < rows) {
                    sparse.add(name);
                    continue;
                }
                int kinds = Set.copyOf(values).size();
                held.put(name, Math.min(kinds, DataEaseDatasetProfile.MANY));
                summarized |= kinds < DataEaseDatasetProfile.MANY && kinds >= rows;
            }
            // A ranking led by "no value" tells little, so these are the last to be picked.
            for (String name : sparse)
                held.put(
                        name,
                        Math.min(
                                Set.copyOf(DataEaseDatasetProfiler.values(sample, name)).size(),
                                DataEaseDatasetProfile.MANY));
            return new DataEaseDatasetProfile(
                    ref.id(),
                    ref.name(),
                    done.isDone(),
                    dates,
                    textDates(f, sample),
                    held,
                    sparse,
                    summarized,
                    steps(f, sample),
                    hints(f, sample, summarized));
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

    /**
     * @param counted whether the chart's numbers are wanted; without them it only groups
     */
    private List<List<Object>> read(
            DataEaseCanvasBuilder.Source source, Chart chart, boolean counted) {
        ObjectNode view =
                builder.draw(
                                chart,
                                source,
                                DataEaseCanvasBuilder.fieldsByName(source.fields()),
                                "0")
                        .view();
        if (!counted) view.putArray("yAxis");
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

    private static final Pattern MONTH = Pattern.compile("月|(?i)month");
    private static final Pattern DAY = Pattern.compile("(\\d{4})[-/](\\d{2})(?:[-/](\\d{2}))?.*");

    /**
     * Whether a date field holds months: every day in the sample is the first of one, and there is
     * more than one of them or the field is called a month.
     */
    private static boolean monthly(String field, List<String> sample) {
        Set<String> days = new HashSet<>();
        for (String v : sample) {
            Matcher m = DAY.matcher(v);
            if (!m.matches() || m.group(3) != null && !"01".equals(m.group(3))) return false;
            days.add(m.group(1) + m.group(2));
        }
        return days.size() > 1 || !days.isEmpty() && MONTH.matcher(field).find();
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

    /** Fields whose groups follow one another, as far as the sample shows them. */
    private static Map<String, List<String>> steps(JsonNode fields, JsonNode preview) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (JsonNode f : fields.path("dimensionList")) {
            String name = f.path("name").asText();
            if (f.path("deType").asInt() == 1
                    || DataEaseFieldRules.identifier(name)
                    || DataEaseFieldRules.person(name)) continue;
            List<String> found =
                    DataEaseSteps.ordered(DataEaseDatasetProfiler.values(preview, name));
            if (found != null) out.put(name, found);
        }
        return out;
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
                    Listed listed = names.get(key);
                    // Read for the list a moment ago; one still queued there would come too late.
                    boolean known =
                            listed != null
                                    && listed.at().plus(KEEP).isAfter(now)
                                    && listed.fields().isDone()
                                    && !listed.fields().isCompletedExceptionally();
                    return new Live(
                            userId,
                            ref,
                            known
                                    ? listed.fields()
                                    : submit(
                                            Rank.FIELDS,
                                            userId,
                                            () -> client.chartFields(ref.id())));
                });
    }

    /** The fields of a dataset that is only listed, with no sample of its data. */
    private record Listed(CompletableFuture<JsonNode> fields, Instant at) {}

    private final Map<String, Listed> names = new ConcurrentHashMap<>();

    /**
     * Fields of a dataset nobody has picked yet: what they are called and nothing else, so no data
     * is read. It waits behind everything people have asked for themselves.
     *
     * @param again reads them anew, for somebody who has just renamed them
     */
    CompletableFuture<JsonNode> listed(
            String owner, String userId, DataEaseDashboardService.DatasetRef ref, boolean again) {
        String key = owner + "|" + ref.id();
        Instant now = clock.instant();
        if (again) live.remove(key);
        Live l = live.get(key);
        if (l != null && l.started.plus(KEEP).isAfter(now) && !l.fields.isCompletedExceptionally())
            return l.fields;
        return names.compute(
                        key,
                        (k, had) -> {
                            boolean usable =
                                    !again
                                            && had != null
                                            && had.at().plus(KEEP).isAfter(now)
                                            && !had.fields().isCompletedExceptionally();
                            if (usable) return had;
                            if (names.size() > 2000)
                                names.values().removeIf(n -> !n.at().plus(KEEP).isAfter(now));
                            return new Listed(
                                    submit(
                                            again ? Rank.FIELDS : Rank.LIST,
                                            userId,
                                            () -> client.chartFields(ref.id())),
                                    now);
                        })
                .fields();
    }

    /** Names of fields that do not say in Chinese what they are. */
    static List<String> foreign(JsonNode fields) {
        return DataEaseCanvasBuilder.describeFields(fields).stream()
                .map(f -> String.valueOf(f.get("name")))
                // DataEase's own count of rows is no field of the dataset.
                .filter(n -> !ROWS.equals(n) && !DataEaseFieldRules.chinese(n))
                .toList();
    }

    /** Starts reading, or finds what is under way; what is known so far comes back at once. */
    DataEaseDatasetProfile profile(
            String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        return live(owner, userId, ref).snapshot();
    }

    /** Finds out ahead what is going on in a dataset lately; nobody waits for it. */
    void prepare(String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        live(owner, userId, ref).prepare();
    }

    /** What the dataset's fields hold, read when somebody asks. */
    Values values(String owner, String userId, DataEaseDashboardService.DatasetRef ref) {
        return new Values() {
            @Override
            public List<String> of(String field) {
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

    /** The sample's values of a field, most frequent first; asks nothing. */
    List<String> seen(
            String owner, String userId, DataEaseDashboardService.DatasetRef ref, String field) {
        return live(owner, userId, ref).sampled(field);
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
     * Starts reading them all, then waits until all are done or the time is up. The time counts from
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
