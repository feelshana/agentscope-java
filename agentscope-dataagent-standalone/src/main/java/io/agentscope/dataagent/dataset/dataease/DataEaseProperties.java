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
package io.agentscope.dataagent.dataset.dataease;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Connection to an external DataEase 2.10.x server used to build dashboards from chat. */
@Component
@ConfigurationProperties(prefix = "dataagent.dataease")
public class DataEaseProperties {
    private boolean enabled;

    /** Server address the platform calls, without the /de2api suffix. */
    private String baseUrl = "http://localhost:8100";

    /** Address the browser opens for the DataEase editor; defaults to baseUrl. */
    private String publicUrl = "";

    private String username = "admin";
    private String password = "";

    /** Folder id that receives generated dashboards; 0 is the DataEase root. */
    private long folderId;

    /**
     * Classpath chart templates; must be exported from the editor users will open the dashboards
     * in, so customized editors get their own extra fields.
     */
    private String templates = "dataease/defaults-v2.10.15.json";

    /**
     * "standard" for open-source DataEase; "selfreport" for the self-report customized editor,
     * whose saveCanvas also files the dashboard into the self-report directory and permissions.
     */
    private String saveMode = "standard";

    /** Self-report directory id (sdar) that receives new dashboards. */
    private String directoryId = "";

    /** Self-report operator ids given manage and view permission on new dashboards. */
    private java.util.List<String> operatorIds = new java.util.ArrayList<>();

    /** DataEase version the editor sends as checkVersion. */
    private String checkVersion = "2.10.15";

    /** Self-report backend root, e.g. https://dc.migu.cn/sdar (selfreport mode). */
    private String sdarUrl = "";

    /** Cookie that carries the self-report login on the shared domain. */
    private String biSessionCookie = "easyBiSession";

    /**
     * Local development only: a self-report login used when the request carries none, because a
     * page outside the self-report domain receives no cookie. Set by the developer through the
     * environment; never in shared configuration.
     */
    private String devBiSession = "";

    /** Local development only: DataEase token paired with {@link #devBiSession}. */
    private String devDeToken = "";

    /**
     * How many existing dashboards on each dataset the assistant may read as usage hints; 0 builds
     * from the dataset's own fields and sample only, as for a dataset nobody has charted yet.
     */
    private int usageDashboards = 3;

    /** Reads of datasets (fields, samples, recent values) that run at once, over all users. */
    private int profileConcurrency = 8;

    /** Longest wait for the recent values of one field; without them the sample has to do. */
    private int profileTimeoutSeconds = 15;

    /** How long making an outline waits for fields and samples that are still being read. */
    private int outlineWaitSeconds = 20;

    public int getUsageDashboards() {
        return usageDashboards;
    }

    public void setUsageDashboards(int usageDashboards) {
        this.usageDashboards = usageDashboards;
    }

    public int getProfileConcurrency() {
        return profileConcurrency;
    }

    public void setProfileConcurrency(int profileConcurrency) {
        this.profileConcurrency = profileConcurrency;
    }

    public int getProfileTimeoutSeconds() {
        return profileTimeoutSeconds;
    }

    public void setProfileTimeoutSeconds(int profileTimeoutSeconds) {
        this.profileTimeoutSeconds = profileTimeoutSeconds;
    }

    public int getOutlineWaitSeconds() {
        return outlineWaitSeconds;
    }

    public void setOutlineWaitSeconds(int outlineWaitSeconds) {
        this.outlineWaitSeconds = outlineWaitSeconds;
    }

    public String getSdarUrl() {
        return sdarUrl;
    }

    public void setSdarUrl(String sdarUrl) {
        this.sdarUrl = sdarUrl;
    }

    public String getBiSessionCookie() {
        return biSessionCookie;
    }

    public void setBiSessionCookie(String biSessionCookie) {
        this.biSessionCookie = biSessionCookie;
    }

    public String getDevBiSession() {
        return devBiSession;
    }

    public void setDevBiSession(String devBiSession) {
        this.devBiSession = devBiSession;
    }

    public String getDevDeToken() {
        return devDeToken;
    }

    public void setDevDeToken(String devDeToken) {
        this.devDeToken = devDeToken;
    }

    public boolean selfReport() {
        return "selfreport".equalsIgnoreCase(saveMode);
    }

    public String getSaveMode() {
        return saveMode;
    }

    public void setSaveMode(String saveMode) {
        this.saveMode = saveMode;
    }

    public String getDirectoryId() {
        return directoryId;
    }

    public void setDirectoryId(String directoryId) {
        this.directoryId = directoryId;
    }

    public java.util.List<String> getOperatorIds() {
        return operatorIds;
    }

    public void setOperatorIds(java.util.List<String> operatorIds) {
        this.operatorIds = operatorIds == null ? new java.util.ArrayList<>() : operatorIds;
    }

    public String getCheckVersion() {
        return checkVersion;
    }

    public void setCheckVersion(String checkVersion) {
        this.checkVersion = checkVersion;
    }

    public String getTemplates() {
        return templates;
    }

    public void setTemplates(String templates) {
        this.templates = templates;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getPublicUrl() {
        return publicUrl;
    }

    public void setPublicUrl(String publicUrl) {
        this.publicUrl = publicUrl;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public long getFolderId() {
        return folderId;
    }

    public void setFolderId(long folderId) {
        this.folderId = folderId;
    }

    /** Browser-facing root, without a trailing slash. */
    public String browserRoot() {
        String root = publicUrl == null || publicUrl.isBlank() ? baseUrl : publicUrl;
        return root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
    }
}
