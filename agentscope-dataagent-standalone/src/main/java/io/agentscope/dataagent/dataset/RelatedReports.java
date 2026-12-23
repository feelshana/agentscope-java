package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * spec172: names the BI reports people configured for the tables a query read. The names and ids
 * are read when the query runs, so a saved answer keeps what it showed. Reports are an addition to
 * the answer: when they cannot be told the query still succeeds, without them.
 */
@Component
public class RelatedReports {
    private static final Logger log = LoggerFactory.getLogger(RelatedReports.class);

    private final DatasetRepository datasets;

    public RelatedReports(DatasetRepository datasets) {
        this.datasets = datasets;
    }

    /** Adds {@code sources} and {@code offline} to a query's receipt when the query has any. */
    public void describe(
            Map<String, Object> receipt,
            String groupId,
            Path published,
            String tool,
            Map<String, Object> args,
            String payload) {
        try {
            QuerySources.Result read = QuerySources.of(published, tool, args, payload);
            if (read.empty()) return;
            List<DatasetEntity> known =
                    read.tables().isEmpty() ? List.of() : datasets.findByGroupId(groupId);
            List<Map<String, Object>> sources = new ArrayList<>();
            for (QuerySources.Table t : read.tables()) {
                Map<String, Object> source = new LinkedHashMap<>();
                source.put("table", t.table());
                DatasetEntity dataset = dataset(known, t);
                if (dataset != null && dataset.getReportId() != null) {
                    source.put("reportName", dataset.getReportName());
                    source.put("reportId", dataset.getReportId());
                }
                if (!t.calibers().isEmpty()) source.put("calibers", t.calibers());
                sources.add(source);
            }
            if (!sources.isEmpty()) receipt.put("sources", sources);
            if (!read.offline().isEmpty()) receipt.put("offline", read.offline());
        } catch (RuntimeException e) {
            log.warn("Related reports skipped for knowledge base {}: {}", groupId, e.toString());
        }
    }

    /** The dataset of a physical table; none when several could be meant. */
    private static DatasetEntity dataset(List<DatasetEntity> known, QuerySources.Table t) {
        List<DatasetEntity> named =
                known.stream().filter(d -> t.table().equalsIgnoreCase(d.getTableName())).toList();
        if (named.size() > 1 && t.schema() != null)
            named =
                    named.stream()
                            .filter(d -> t.schema().equalsIgnoreCase(d.getSchemaName()))
                            .toList();
        return named.size() == 1 ? named.get(0) : null;
    }
}
