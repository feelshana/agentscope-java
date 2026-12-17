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

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SavedQueryRepository extends JpaRepository<SavedQueryEntity, String> {
    List<SavedQueryEntity> findByUserIdAndAgentIdOrderByLastUsedAtMsDescIdDesc(
            String userId, String agentId, Pageable page);

    long countByUserIdAndAgentId(String userId, String agentId);

    Optional<SavedQueryEntity> findByUserIdAndAgentIdAndSourceAnswerId(
            String userId, String agentId, String answer);

    Optional<SavedQueryEntity> findByIdAndUserId(String id, String userId);

    @Modifying
    @Query("update SavedQueryEntity s set s.lastUsedAtMs=:now where s.id=:id and s.userId=:user")
    int touch(String id, String user, long now);
}
