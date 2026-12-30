package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Bounded product status for one native generation; full conversation stays in the transcript. */
public record DashboardGeneration(
        String id,
        String userId,
        String processId,
        String status,
        String phase,
        String startedAt,
        String finishedAt,
        String baseRevision,
        String checkpointRevision,
        String resultRevision,
        int autoAttempt,
        String message,
        String answer,
        String error,
        @JsonInclude(JsonInclude.Include.NON_NULL) String panelId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String retryMessage,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean readOnly,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean panelScopeBlocked) {
    public static final String FILE_NAME = "generation.json";

    public boolean active() {
        return "QUEUED".equals(status) || "RUNNING".equals(status) || "CHECKING".equals(status);
    }

    public DashboardGeneration progress(
            String nextStatus,
            String nextPhase,
            String nextAnswer,
            String nextError,
            String finished,
            String revision) {
        return progress(
                nextStatus,
                nextPhase,
                nextAnswer,
                nextError,
                finished,
                revision,
                checkpointRevision,
                false);
    }

    /** A completed unchanged turn can retain the previous undo target after rollback is settled. */
    public DashboardGeneration progress(
            String nextStatus,
            String nextPhase,
            String nextAnswer,
            String nextError,
            String finished,
            String revision,
            String undoRevision,
            boolean scopeBlocked) {
        return new DashboardGeneration(
                id,
                userId,
                processId,
                nextStatus,
                nextPhase,
                startedAt,
                finished,
                baseRevision,
                undoRevision,
                revision,
                autoAttempt,
                message,
                nextAnswer,
                nextError,
                panelId,
                retryMessage,
                readOnly,
                scopeBlocked);
    }
}
