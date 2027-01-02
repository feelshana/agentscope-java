package io.agentscope.dataagent.dataset.dataease;

import io.agentscope.dataagent.dataset.DatasetException;

/**
 * The self-report login is missing or over. The platform's own login still holds, so this must not
 * travel as 401: the page would take it for its own and throw away what people are working on.
 */
public final class SelfReportSignedOutException extends DatasetException {
    public static final int STATUS = 424;
    public static final String CODE = "SELF_REPORT_SIGNED_OUT";

    static final String EXPIRED = "自助报表登录已过期，请刷新自助报表页面，再点重试";
    static final String MISSING = "还没有登录自助报表，请先登录自助报表，再点重试";

    public SelfReportSignedOutException(String message) {
        super(message, STATUS);
    }
}
