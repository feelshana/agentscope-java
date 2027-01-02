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
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Status;
import io.agentscope.dataagent.dataset.dataease.JpaDataEaseOutlineStore;
import java.util.List;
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
class JpaDataEaseOutlineStoreTest {

    @Autowired private DataEaseOutlineRepository repository;

    private static DataEaseOutline outline(int version, String title) {
        return outline(version, title, Status.DRAFT);
    }

    private static DataEaseOutline outline(int version, String title, Status status) {
        return new DataEaseOutline(
                version,
                version - 1,
                status,
                "MANUAL",
                0,
                title,
                null,
                new DataEaseOutline.Period(true, 30, null, "day", null, null, null),
                "dark",
                "trend",
                "forest",
                List.of(),
                List.of(),
                List.of());
    }

    @Test
    void keepsVersionsPerUserAndNeverOverwritesOneThatIsTaken() {
        var store = new JpaDataEaseOutlineStore(repository, new ObjectMapper());
        for (int v = 1; v <= 25; v++)
            assertThat(store.add("alice", "c1", outline(v, "第" + v + "版"))).isTrue();
        assertThat(store.add("alice", "c1", outline(25, "同时改的"))).isFalse();
        assertThat(store.latest("alice", "c1")).isEqualTo(outline(25, "第25版"));
        assertThat(store.version("alice", "c1", 5)).isNull();
        assertThat(store.version("alice", "c1", 6)).isNotNull();

        assertThat(store.latest("bob", "c1")).isNull();
        assertThat(store.add("bob", "c1", outline(1, "别人的"))).isTrue();

        store.update("alice", "c1", outline(25, "第25版", Status.BUILT));
        assertThat(store.latest("alice", "c1").status()).isEqualTo(Status.BUILT);

        store.delete("alice", "c1");
        assertThat(store.latest("alice", "c1")).isNull();
        assertThat(store.latest("bob", "c1").title()).isEqualTo("别人的");
        store.delete("bob", "c1");
    }
}
