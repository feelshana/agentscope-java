package io.agentscope.dataagent.dataset;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A published table answered by the user's words (spec165), for tests of other packages. */
public final class LookupFixture {
    private LookupFixture() {}

    /** Table {@code vip}: screen and kind; 足球 exists in two places. */
    public static void publish(Path published) throws Exception {
        Files.createDirectories(published.resolve("models/vip"));
        Files.createDirectories(published.resolve("calibers"));
        Files.writeString(
                published.resolve("models/vip/metadata.yml"),
                """
                name: vip
                columns:
                  - {name: day, type: VARCHAR}
                  - {name: kind, type: VARCHAR}
                  - {name: item, type: VARCHAR}
                  - {name: cnt, type: BIGINT}
                """);
        String yaml =
                """
                model: vip
                scenario:
                  subject: 会员人数
                  audience: {name: 会员}
                  time: {column: day, grain: day, format: yyyymmdd}
                  measures:
                    - {column: cnt, name: members, label: 在订会员数, default: true}
                calibers:
                  - {name: 全部会员, where: {kind: 全部, item: 全部}}
                lookup: {totals: [全部]}
                """;
        Files.writeString(published.resolve("calibers/vip.yml"), yaml);
        CaliberCompiler.sync(published);
        CaliberList list = CaliberList.parse("calibers/vip.yml", yaml).list();
        List<NameCatalog.Row> rows = new ArrayList<>();
        rows.add(new NameCatalog.Row("20261205", List.of("全部", "全部"), List.of("10")));
        rows.add(new NameCatalog.Row("20261205", List.of("赛事", "足球"), List.of("6")));
        rows.add(new NameCatalog.Row("20261205", List.of("公网", "足球"), List.of("2")));
        RowCatalogs.store(
                published,
                "calibers/vip.yml",
                RowCatalogs.catalog(list, DimensionDictionary.EMPTY, rows),
                rows);
    }
}
