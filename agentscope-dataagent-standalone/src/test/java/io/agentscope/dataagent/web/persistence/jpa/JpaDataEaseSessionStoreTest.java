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
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.JpaDataEaseSessionStore;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

@DataJpaTest
@TestPropertySource(properties = {"spring.sql.init.mode=never"})
@Tag("integration")
class JpaDataEaseSessionStoreTest {

    @Autowired private DataEaseConversationRepository repository;

    @Test
    void deletesOnlyTheUsersOwnConversation() {
        var store = new JpaDataEaseSessionStore(repository, new ObjectMapper());
        var session =
                new DataEaseDashboardService.Session(
                        "c1",
                        List.of(new DataEaseDashboardService.DatasetRef("900", "数据集")),
                        "555",
                        "看板",
                        null,
                        "58",
                        null,
                        null);
        store.put("alice", session);
        store.put("bob", session);

        store.delete("alice", "c1");
        store.delete("alice", "missing");

        assertThat(store.get("alice", "c1")).isNull();
        assertThat(store.list("alice", 10)).isEmpty();
        assertThat(store.list("bob", 10)).hasSize(1);
    }
}
