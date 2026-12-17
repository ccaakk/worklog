package com.worklog.web;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ApiMaps {
    private ApiMaps() {
    }

    /** Small ordered map builder; unlike Map.of it accepts null values. */
    public static Map<String, Object> of(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
