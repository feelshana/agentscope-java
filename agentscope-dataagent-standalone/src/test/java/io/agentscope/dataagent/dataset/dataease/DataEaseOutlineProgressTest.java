/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Charts are named while the outline is still being written, however the model cuts its words. */
class DataEaseOutlineProgressTest {
    private static final String OUTLINE =
            """
            {"title":"平台\\"使用\\" [概览]","datasets":[{"dataset":"日志","section":"使用{情况}"}],
             "charts":[
              {"dataset":"日志","type":"indicator","title":"操作次数","measures":[{"field":"记录数*"}]},
              {"dataset":"日志","type":"line","title":"每日 \\"人数\\" {去重}","dimensions":["操作时间"],"measures":[{"field":"操作人ID","agg":"count_distinct"}]},
              {"dataset":"用户","type":"pie-donut","title":"构成","dimensions":["类型"],"measures":[{"field":"记录数*"}]}],
             "dateFilter":{"recent":7}}
            """;

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseOutlineProgress progress = new DataEaseOutlineProgress(json);

    private List<String> titles(String call, String arguments, int piece) {
        List<String> out = new ArrayList<>();
        progress.accept(call, "de_propose_outline", "");
        for (int i = 0; i < arguments.length(); i += piece)
            for (Map<String, String> c :
                    progress.accept(
                            call,
                            "__fragment__",
                            arguments.substring(i, Math.min(arguments.length(), i + piece))))
                out.add(c.get("title"));
        return out;
    }

    @Test
    void theOutlineIsReadAsTextInsideTheArguments() throws Exception {
        String arguments = json.writeValueAsString(Map.of("outline", OUTLINE));
        for (int piece : List.of(1, 7, 10_000))
            assertThat(titles("call-" + piece, arguments, piece))
                    .containsExactly("操作次数", "每日 \"人数\" {去重}", "构成");
    }

    @Test
    void escapedLettersAndAPlainObjectAreReadToo() {
        assertThat(
                        titles(
                                "a",
                                "{\"outline\":\"{\\\"charts\\\":[{\\\"title\\\":\\\"\\u6b21\\u6570\\\"}]}\"}",
                                1))
                .containsExactly("次数");
        assertThat(titles("b", "{\"outline\": " + OUTLINE + "}", 3)).hasSize(3);
    }

    @Test
    void aChartIsNamedAsSoonAsItIsComplete() {
        progress.accept("a", "de_propose_outline", "{\"outline\":{\"charts\":[{\"type\":\"bar\",");
        assertThat(progress.accept("a", null, "\"title\":\"模块排行\",\"dataset\":\"日志\"")).isEmpty();
        assertThat(progress.accept("a", null, "}"))
                .containsExactly(Map.of("type", "bar", "title", "模块排行", "dataset", "日志"));
    }

    @Test
    void otherToolsAndBrokenTextSayNothingAndASecondTryStartsOver() {
        assertThat(
                        progress.accept(
                                "x",
                                "de_edit_outline",
                                "{\"outline\":{\"charts\":[{\"title\":\"a\"}]}}"))
                .isEmpty();
        assertThat(titles("a", "{\"outline\":\"{\\\"charts\\\":[{\\\"title\\\" oops}]}\"}", 2))
                .isEmpty();
        assertThat(titles("b", "{\"outline\":{\"charts\":[{\"title\":\"再来\"}]}}", 4))
                .containsExactly("再来");
    }
}
