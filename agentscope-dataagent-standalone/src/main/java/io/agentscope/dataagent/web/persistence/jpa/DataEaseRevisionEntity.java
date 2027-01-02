package io.agentscope.dataagent.web.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * A finished DataEase dashboard as it was before one change, for undo. The definition is gzipped
 * JSON: charts, layout and styles, no query results.
 */
@Entity
@Table(name = "dataagent_dataease_revision")
@IdClass(DataEaseRevisionEntity.Key.class)
public class DataEaseRevisionEntity {

    @Id
    @Column(name = "conv_key", length = 320, nullable = false)
    private String conversation;

    @Id
    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "name", length = 200, nullable = false)
    private String name;

    /** What the change after this version did, in the user's words where there are any. */
    @Column(name = "summary", length = 500)
    private String summary;

    @Column(name = "definition", columnDefinition = "LONGBLOB", nullable = false)
    private byte[] definition;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected DataEaseRevisionEntity() {}

    public DataEaseRevisionEntity(
            String conversation, int version, String name, String summary, byte[] definition) {
        this.conversation = conversation;
        this.version = version;
        this.name = name;
        this.summary = summary;
        this.definition = definition;
        this.createdAt = Instant.now();
    }

    public String getConversation() {
        return conversation;
    }

    public int getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getSummary() {
        return summary;
    }

    public byte[] getDefinition() {
        return definition;
    }

    /** Composite key class for {@link IdClass} mapping. */
    public static class Key implements Serializable {
        private String conversation;
        private int version;

        public Key() {}

        public Key(String conversation, int version) {
            this.conversation = conversation;
            this.version = version;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k
                    && version == k.version
                    && Objects.equals(conversation, k.conversation);
        }

        @Override
        public int hashCode() {
            return Objects.hash(conversation, version);
        }
    }
}
