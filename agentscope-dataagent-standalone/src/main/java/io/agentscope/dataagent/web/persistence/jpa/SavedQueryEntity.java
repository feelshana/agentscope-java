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

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(
        name = "saved_query",
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uq_saved_answer",
                        columnNames = {"user_id", "agent_id", "source_answer_id"}),
        indexes = @Index(name = "ix_saved_recent", columnList = "user_id,agent_id,last_used_at_ms"))
public class SavedQueryEntity {
    @Id
    @Column(length = 64)
    public String id;

    @Column(name = "user_id", nullable = false, length = 128)
    public String userId;

    @Column(name = "agent_id", nullable = false, length = 64)
    public String agentId;

    @Column(nullable = false, length = 160)
    public String title;

    @Column(nullable = false, length = 4000)
    public String question;

    @Column(name = "group_id", length = 128)
    public String groupId;

    @Column(name = "group_name", length = 160)
    public String groupName;

    @Column(name = "needs_selection")
    public Boolean needsSelection;

    @Column(name = "source_session_key")
    public String sourceSessionKey;

    @Column(name = "source_answer_id", length = 128, nullable = false)
    public String sourceAnswerId;

    @Column(name = "created_at_ms", nullable = false)
    public long createdAtMs;

    @Column(name = "updated_at_ms", nullable = false)
    public long updatedAtMs;

    @Column(name = "last_used_at_ms", nullable = false)
    public long lastUsedAtMs;
}
