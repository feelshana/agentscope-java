package io.agentscope.dataagent.web.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import org.springframework.data.domain.Persistable;

/**
 * One version of a DataEase dashboard outline. Versions are only ever inserted, so of two changes
 * based on the same version the second fails on the primary key; just the status changes later.
 * Holds field names, titles and settings, never query results or credentials.
 */
@Entity
@Table(name = "dataagent_dataease_outline")
@IdClass(DataEaseOutlineEntity.Key.class)
public class DataEaseOutlineEntity implements Persistable<DataEaseOutlineEntity.Key> {
    @Id
    @Column(name = "conv_key", length = 320, nullable = false)
    private String conversation;

    @Id
    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "status", length = 16, nullable = false)
    private String status;

    @Column(name = "outline", columnDefinition = "MEDIUMTEXT", nullable = false)
    private String outline;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient private boolean fresh;

    protected DataEaseOutlineEntity() {}

    public DataEaseOutlineEntity(String conversation, int version, String status, String outline) {
        this.conversation = conversation;
        this.version = version;
        this.fresh = true;
        update(status, outline);
    }

    public final void update(String status, String outline) {
        this.status = status;
        this.outline = outline;
        this.updatedAt = Instant.now();
    }

    public String getOutline() {
        return outline;
    }

    @Override
    public Key getId() {
        return new Key(conversation, version);
    }

    @Override
    public boolean isNew() {
        return fresh;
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
