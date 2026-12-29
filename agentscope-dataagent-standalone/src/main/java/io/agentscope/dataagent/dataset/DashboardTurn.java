package io.agentscope.dataagent.dataset;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Server-bound identity and bounded SQL samples, scoped to a single native dashboard turn. */
public final class DashboardTurn {
    private final String dashboardId;
    private final String generationId;
    private final boolean existingDraft;
    private final boolean readOnly;
    private volatile boolean modelRequested;
    private final ConcurrentHashMap<String, String> samples = new ConcurrentHashMap<>();

    public DashboardTurn(String dashboardId) {
        this(dashboardId, null);
    }

    public DashboardTurn(String dashboardId, String generationId) {
        this(dashboardId, generationId, false, false);
    }

    public DashboardTurn(
            String dashboardId, String generationId, boolean existingDraft, boolean readOnly) {
        this.dashboardId = dashboardId;
        this.generationId = generationId;
        this.existingDraft = existingDraft;
        this.readOnly = readOnly;
    }

    public boolean existingDraft() {
        return existingDraft;
    }

    public boolean readOnly() {
        return readOnly;
    }

    /** A tool can request context, never an authorization or a different knowledge base. */
    public void requestModel() {
        modelRequested = true;
    }

    public boolean modelDeferred() {
        return existingDraft && !modelRequested;
    }

    String generationId() {
        return generationId;
    }

    public String dashboardId() {
        return dashboardId;
    }

    /** Callers must check current access and time windows even on a hit. */
    public String sample(String sql, Supplier<String> fetch) {
        if (samples.size() >= 16 && !samples.containsKey(sql)) return fetch.get();
        String result = samples.computeIfAbsent(sql, unused -> fetch.get());
        if (result.length() > 16384) samples.remove(sql, result);
        return result;
    }
}
