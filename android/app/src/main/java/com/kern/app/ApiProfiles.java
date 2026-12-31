package com.kern.app;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.net.URL;
import java.util.Locale;

/** Private, version-independent settings for each OpenAI-compatible endpoint. */
public final class ApiProfiles {
    private static final String PREFIX = "remote_profile_v1_";

    public static final class Config {
        public final String base, key, model;
        public Config(String base, String key, String model) {
            this.base = base.trim(); this.key = key.trim(); this.model = model.trim();
        }
    }

    private ApiProfiles() {}

    private static String profileKey(String base) throws Exception {
        URL endpoint = new URL(RemoteApi.endpoint(base));
        String host = endpoint.getHost().toLowerCase(Locale.ROOT);
        int port = endpoint.getPort();
        String path = endpoint.getPath();
        // DeepSeek documents both forms for the same API. Existing installations
        // may have saved the root before the /v1 preset was introduced.
        if (host.equals("api.deepseek.com") && path.equals("/chat/completions")) {
            path = "/v1/chat/completions";
        }
        return PREFIX + "https://" + host + (port < 0 || port == 443 ? "" : ":" + port) + path;
    }

    public static boolean sameEndpoint(String first, String second) {
        try { return profileKey(first).equals(profileKey(second)); }
        catch (Exception ignored) { return false; }
    }

    public static Config active(Context context) {
        SharedPreferences prefs = App.prefs(context);
        Config config = new Config(prefs.getString(RemoteApi.BASE, ""),
                prefs.getString(RemoteApi.KEY, ""), prefs.getString(RemoteApi.MODEL, ""));
        // Preserve the previously saved single-provider config on upgrade.
        try {
            if (!prefs.contains(profileKey(config.base))) remember(context, config);
        } catch (Exception ignored) {}
        return config;
    }

    public static Config load(Context context, String base) {
        try {
            String raw = App.prefs(context).getString(profileKey(base), "");
            if (!raw.isEmpty()) {
                JSONObject object = new JSONObject(raw);
                return new Config(base, object.optString("key"), object.optString("model"));
            }
        } catch (Exception ignored) {}
        return new Config(base, "", "");
    }

    public static void remember(Context context, Config config) {
        try {
            if (config.key.indexOf('\r') >= 0 || config.key.indexOf('\n') >= 0) return;
            JSONObject object = new JSONObject().put("key", config.key).put("model", config.model);
            App.prefs(context).edit().putString(profileKey(config.base), object.toString()).apply();
        } catch (Exception ignored) {
            // Incomplete addresses are drafts, never credential destinations.
        }
    }

    public static void saveActive(Context context, Config config, boolean enabled) {
        remember(context, config);
        App.prefs(context).edit().putString(RemoteApi.BASE, config.base)
                .putString(RemoteApi.KEY, config.key).putString(RemoteApi.MODEL, config.model)
                .putBoolean(RemoteApi.ENABLED, enabled).apply();
    }
}
