package com.eventbot.imagereply;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Loaded once per Lambda execution environment (cached across warm invocations as a static field).
 * To add or change keywords: edit src/main/resources/triggers.json and redeploy - this Lambda
 * doesn't need to know the listener's keyword list is in sync, just its own copy of the mapping.
 */
public class TriggerMap {

    private static final Map<String, String> TRIGGERS = load();

    private static Map<String, String> load() {
        try (InputStream in = TriggerMap.class.getResourceAsStream("/triggers.json")) {
            if (in == null) {
                System.err.println("triggers.json not found on classpath - no keywords configured.");
                return new LinkedHashMap<>();
            }
            Type type = new TypeToken<LinkedHashMap<String, String>>() {}.getType();
            return new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), type);
        } catch (Exception e) {
            System.err.println("Failed to load triggers.json: " + e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    public static String getS3KeyForKeyword(String keyword) {
        return TRIGGERS.get(keyword);
    }
}
