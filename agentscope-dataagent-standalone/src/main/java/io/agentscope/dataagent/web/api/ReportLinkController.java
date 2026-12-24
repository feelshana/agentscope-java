package io.agentscope.dataagent.web.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** spec172: where related BI reports open; signed-in pages append the report id. */
@RestController
public class ReportLinkController {
    private final String urlPrefix;

    public ReportLinkController(@Value("${dataagent.report.url-prefix:}") String urlPrefix) {
        this.urlPrefix = urlPrefix == null ? "" : urlPrefix.strip();
    }

    public record ReportLink(String urlPrefix) {}

    @GetMapping("/api/report-link")
    public ReportLink reportLink() {
        return new ReportLink(urlPrefix);
    }
}
