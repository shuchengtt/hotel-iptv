package com.example.iptv.legacy.data;

import org.json.JSONObject;

public final class PushEventParser {
    public Long publishedVersion(String json) {
        try {
            JSONObject value = new JSONObject(json);
            if (!"config_published".equals(value.optString("type"))) {
                return null;
            }
            long version = value.optLong("version", 0L);
            return version > 0L ? Long.valueOf(version) : null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
