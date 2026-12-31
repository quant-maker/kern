package com.kern.app;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Optional OpenAI-compatible provider for keyboard replies only. */
public final class RemoteApi {
    public static final String ENABLED = "remote_enabled";
    public static final String BASE = "remote_base";
    public static final String KEY = "remote_key";
    public static final String MODEL = "remote_model";

    public static final class ProviderPreset {
        public final String name, base;
        ProviderPreset(String name, String base) { this.name = name; this.base = base; }
    }

    public static final ProviderPreset[] PROVIDERS = {
            new ProviderPreset("DeepSeek", "https://api.deepseek.com/v1"),
            new ProviderPreset("通义千问（北京）", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
            new ProviderPreset("月之暗面 Moonshot（中国）", "https://api.moonshot.cn/v1"),
            new ProviderPreset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"),
            new ProviderPreset("硅基流动（中国）", "https://api.siliconflow.cn/v1"),
            new ProviderPreset("OpenAI", "https://api.openai.com/v1")
    };
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static int sequence;
    private static HttpURLConnection active;

    private RemoteApi() {}

    public static boolean enabled(Context context) {
        return App.prefs(context).getBoolean(ENABLED, false);
    }

    public static String endpoint(String base) throws Exception {
        URL url = new URL(base.trim());
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost().isEmpty()
                || url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null) {
            throw new IllegalArgumentException("Base URL 需为 HTTPS 地址，不能包含密钥、查询参数或片段");
        }
        String clean = base.trim().replaceAll("/+$", "");
        return clean.endsWith("/chat/completions") ? clean : clean + "/chat/completions";
    }

    public static String validationError(String base, String model) {
        try {
            endpoint(base);
            if (model.trim().isEmpty()) return "请填写 Model";
            return null;
        } catch (Exception e) {
            return "请填写有效的 HTTPS Base URL（通常以 /v1 结尾）";
        }
    }

    public static synchronized void cancel() {
        sequence++;
        if (active != null) active.disconnect();
        active = null;
    }

    public static void submit(Context context, final JSONArray messages, final ReplyEngine.Listener listener) {
        SharedPreferences prefs = App.prefs(context);
        final String base = prefs.getString(BASE, "");
        final String key = prefs.getString(KEY, "");
        final String model = prefs.getString(MODEL, "");
        final int request;
        synchronized (RemoteApi.class) {
            cancel();
            request = sequence;
        }
        IO.execute(() -> {
            HttpURLConnection connection = null;
            try {
                String error = validationError(base, model);
                if (error != null) throw new ApiException(error);
                if (key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0) {
                    throw new ApiException("API Key 不能包含换行");
                }
                listener.onStart();
                connection = (HttpURLConnection) new URL(endpoint(base)).openConnection();
                synchronized (RemoteApi.class) {
                    if (request != sequence) return;
                    active = connection;
                }
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(60000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
                JSONObject body = new JSONObject().put("model", model).put("messages", messages)
                        .put("stream", false).put("max_tokens", 400).put("temperature", 0.8);
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
                int status = connection.getResponseCode();
                // Never echo provider bodies: they can contain credentials or chat text.
                if (status < 200 || status >= 300) {
                    throw new ApiException("第三方 API 返回 HTTP " + status
                            + (status == 401 || status == 403 ? "，请检查 Key 和权限" : "，请检查地址、模型和额度"));
                }
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                try (InputStream in = connection.getInputStream()) {
                    byte[] buffer = new byte[4096];
                    int size;
                    while ((size = in.read(buffer)) != -1) {
                        if (response.size() + size > 1024 * 1024) throw new ApiException("API 响应过大");
                        response.write(buffer, 0, size);
                    }
                }
                JSONObject json = new JSONObject(new String(response.toByteArray(), StandardCharsets.UTF_8));
                JSONArray choices = json.optJSONArray("choices");
                JSONObject first = choices == null ? null : choices.optJSONObject(0);
                JSONObject message = first == null ? null : first.optJSONObject("message");
                String text = message == null ? "" : message.optString("content", "");
                if (text.trim().isEmpty()) throw new ApiException("API 未返回文本回复");
                synchronized (RemoteApi.class) {
                    if (request == sequence) listener.onDone(text, 0);
                }
            } catch (Exception e) {
                String message = e instanceof ApiException
                        ? e.getMessage() : "无法连接第三方 API，请检查网络、地址和服务状态";
                synchronized (RemoteApi.class) {
                    if (request == sequence) listener.onDone(message, -1);
                }
            } finally {
                if (connection != null) connection.disconnect();
                synchronized (RemoteApi.class) {
                    if (request == sequence) active = null;
                }
            }
        });
    }

    private static final class ApiException extends Exception {
        ApiException(String message) { super(message); }
    }
}
