package com.severinu.dynamicpricing.demand;

import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes one JSON object per log line to standard output, which Lambda sends to CloudWatch Logs.
 * CloudWatch Logs Insights discovers the fields of JSON lines automatically, so queries can
 * filter and aggregate on them, for example {@code stats sum(counted) by bin(5m)}.
 *
 * <p>Fields are passed as alternating names and values and keep that order in the line.
 */
final class JsonLog {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private JsonLog() {
    }

    static void info(String message, Object... namesAndValues) {
        write("INFO", message, namesAndValues);
    }

    static void warn(String message, Object... namesAndValues) {
        write("WARN", message, namesAndValues);
    }

    static void error(String message, Object... namesAndValues) {
        write("ERROR", message, namesAndValues);
    }

    private static void write(String level, String message, Object... namesAndValues) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("level", level);
        line.put("message", message);
        for (int i = 0; i + 1 < namesAndValues.length; i += 2) {
            line.put(String.valueOf(namesAndValues[i]), namesAndValues[i + 1]);
        }
        System.out.println(JSON.writeValueAsString(line));
    }
}