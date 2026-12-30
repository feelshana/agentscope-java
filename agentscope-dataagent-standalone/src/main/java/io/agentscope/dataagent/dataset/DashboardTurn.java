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
    private String lastPanel;
    private volatile boolean repeatedPanelRead;
    private volatile DatasetException lastPanelRejection;
    private volatile DatasetException panelStop;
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

    /** Only complete panel reads participate. A later page must always remain reachable. */
    public synchronized boolean recordPanelRead(String panel) {
        if (repeatedPanelRead && panel.equals(lastPanel)) {
            panelStop =
                    lastPanelRejection instanceof DashboardPanelScope.ScopeViolation
                            ? lastPanelRejection
                            : new DatasetException("已多次读取相同的面板内容，本轮已停止。请缩小需求后重试。", 409);
            throw panelStop;
        }
        repeatedPanelRead = panel.equals(lastPanel);
        lastPanel = panel;
        return repeatedPanelRead;
    }

    public boolean repeatedPanelRead() {
        return repeatedPanelRead;
    }

    /** Even a rejected exact replacement can require a fresh look at the original text. */
    public synchronized void resetPanelRead() {
        lastPanel = null;
        repeatedPanelRead = false;
    }

    /** Allow one correction. Only a successful change clears the previous refusal. */
    public synchronized void panelEditRejected(DatasetException failure) {
        boolean retry = lastPanelRejection != null;
        if (!(lastPanelRejection instanceof DashboardPanelScope.ScopeViolation))
            lastPanelRejection = failure;
        if (retry)
            panelStop =
                    lastPanelRejection instanceof DashboardPanelScope.ScopeViolation
                            ? lastPanelRejection
                            : new DatasetException("连续两次未能唯一匹配目标面板原文，本轮已停止。请缩小修改范围后重试。", 409);
        resetPanelRead();
    }

    public synchronized void panelEdited() {
        lastPanelRejection = null;
        resetPanelRead();
    }

    public DatasetException panelStop() {
        return panelStop;
    }

    public DatasetException lastPanelRejection() {
        return lastPanelRejection;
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
