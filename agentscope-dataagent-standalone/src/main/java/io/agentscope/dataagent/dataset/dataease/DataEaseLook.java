package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** How a whole page looks: its background, cards and words, and the colours its charts take. */
record DataEaseLook(DataEaseTheme theme, DataEasePalette palette) {
    /** The look of a stored page, or the one it is closest to. */
    static DataEaseLook near(JsonNode canvasStyle) {
        return new DataEaseLook(
                DataEaseTheme.near(canvasStyle), DataEasePalette.of(chartColors(canvasStyle)));
    }

    static DataEaseLook named(String theme, String palette) {
        return new DataEaseLook(DataEaseTheme.named(theme), DataEasePalette.named(palette));
    }

    List<String> colors() {
        return palette.colors(theme);
    }

    /** The colours the editor gives to every chart people add to a page. */
    static JsonNode chartColors(JsonNode canvasStyle) {
        return canvasStyle.at("/component/chartColor/basicStyle/colors");
    }
}
