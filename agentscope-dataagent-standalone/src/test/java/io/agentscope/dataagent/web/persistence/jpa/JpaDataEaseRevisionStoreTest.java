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
package io.agentscope.dataagent.web.persistence.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.dataease.DataEaseRevisionStore.Revision;
import io.agentscope.dataagent.dataset.dataease.DataEaseRevisionStore.Steps;
import io.agentscope.dataagent.dataset.dataease.JpaDataEaseRevisionStore;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@TestPropertySource(properties = {"spring.sql.init.mode=never"})
@Tag("integration")
// Each call commits by itself, as it does when the page asks.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JpaDataEaseRevisionStoreTest {

    @Autowired private DataEaseRevisionRepository repository;

    private final ObjectMapper json = new ObjectMapper();

    private Revision revision(int n) {
        var views = json.createObjectNode();
        views.putObject("11").put("title", "第" + n + "版");
        return new Revision("看板", "改动" + n, "{\"w\":1}", "[{\"id\":\"11\"}]", views);
    }

    @Test
    void stepsBackThroughTheLastTwentyChangesAfterARestart() {
        var store = new JpaDataEaseRevisionStore(repository, json);
        assertThat(store.steps("alice", "c1")).isEqualTo(new Steps(0, null));
        assertThat(store.peek("alice", "c1")).isNull();
        for (int n = 1; n <= 25; n++) store.push("alice", "c1", revision(n));
        store.push("bob", "c1", revision(99));

        // Another instance, as after a restart.
        var later = new JpaDataEaseRevisionStore(repository, json);
        assertThat(later.steps("alice", "c1")).isEqualTo(new Steps(20, "改动25"));
        assertThat(later.peek("alice", "c1")).isEqualTo(revision(25));
        later.pop("alice", "c1");
        assertThat(later.peek("alice", "c1")).isEqualTo(revision(24));
        later.push("alice", "c1", revision(30));
        assertThat(later.steps("alice", "c1")).isEqualTo(new Steps(20, "改动30"));

        for (int n = 0; n < 20; n++) later.pop("alice", "c1");
        later.pop("alice", "c1");
        assertThat(later.steps("alice", "c1").count()).isZero();
        assertThat(later.steps("bob", "c1").count()).isOne();
        later.delete("bob", "c1");
        assertThat(later.peek("bob", "c1")).isNull();
    }
}
