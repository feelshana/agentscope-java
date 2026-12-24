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

/**
 * The self-report login a request arrived with: the easyBiSession cookie and the DataEase token
 * the self-report page holds. Kept in memory only; never logged or returned to the browser.
 */
public record SelfReportIdentity(String biSession, String deToken) {
    public boolean present() {
        return biSession != null && !biSession.isBlank();
    }

    @Override
    public String toString() {
        return "SelfReportIdentity[redacted]";
    }
}
