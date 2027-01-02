package io.agentscope.dataagent.dataset.dataease;

import io.agentscope.dataagent.dataset.DatasetException;

/**
 * Somebody saved the dashboard in its editor after the last change made here. Going back a version
 * would take their work along, so people decide that themselves.
 */
public final class DataEaseTouchedException extends DatasetException {
    public static final String CODE = "CHANGED_IN_EDITOR";

    DataEaseTouchedException() {
        super("之后有人在自助报表里手动改过这张仪表盘，撤销会把手动改的内容一起去掉", 409);
    }
}
