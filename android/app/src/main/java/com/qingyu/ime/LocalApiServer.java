package com.qingyu.ime;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local OpenAI-compatible endpoint owned by Qingyu.
 *
 * <p>It is deliberately bound to loopback only. The same llama context used by
 * the IME is reused, so there is no second GGUF or llama.cpp runtime.</p>
 */
public final class LocalApiServer {
    private static final String TAG = "QingyuApi";
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LINE_BYTES = 16 * 1024;

    private final Context ctx;
    private final int port;
    private final String apiKey;
    private ServerSocket server;
    private ExecutorService workers;
    private Thread acceptThread;
    private volatile boolean running;

    public LocalApiServer(Context ctx, int port, String apiKey) {
        this.ctx = ctx.getApplicationContext();
        this.port = port;
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    public void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
        } catch (IOException e) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
        server = ss;
        workers = Executors.newCachedThreadPool();
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "qingyu-api-accept");
        acceptThread.start();
    }

    public void stop() {
        running = false;
        ServerSocket ss = server;
        server = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket socket = server.accept();
                ExecutorService ex = workers;
                if (ex == null) {
                    socket.close();
                    return;
                }
                ex.execute(new Runnable() {
                    @Override
                    public void run() {
                        handle(socket);
                    }
                });
            } catch (IOException e) {
                if (running) Log.w(TAG, "accept failed", e);
            } catch (Throwable e) {
                if (running) Log.w(TAG, "accept loop failed", e);
            }
        }
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(60_000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            Request req;
            try {
                req = readRequest(in, out);
            } catch (RequestError e) {
                writeError(out, e.status, e.getMessage());
                return;
            }
            if (req == null) return;
            String path = pathOnly(req.path);

            if ("OPTIONS".equals(req.method)) {
                writeNoContent(out);
                return;
            }
            if ("/health".equals(path)) {
                JSONObject health = new JSONObject();
                health.put("ok", true);
                health.put("service", "qingyu-local-api");
                health.put("model", ModelManager.defaultModelId(ctx));
                writeJson(out, 200, health);
                return;
            }
            if (!authorized(req)) {
                writeError(out, 401, "Invalid or missing API key");
                return;
            }
            if ("GET".equals(req.method) && ("/v1/models".equals(path) || "/models".equals(path))) {
                handleModels(out);
                return;
            }
            if ("POST".equals(req.method)
                    && ("/v1/chat/completions".equals(path) || "/chat/completions".equals(path))) {
                handleChatCompletions(req, out);
                return;
            }
            writeError(out, 404, "Not found: " + path);
        } catch (Throwable e) {
            Log.e(TAG, "request failed", e);
        }
    }

    private void handleModels(OutputStream out) throws Exception {
        JSONObject root = new JSONObject();
        root.put("object", "list");
        JSONArray data = new JSONArray();
        String id = ModelManager.defaultModelId(ctx);
        if (id != null && !id.isEmpty() && ModelManager.resolvePath(ctx, id) != null) {
            JSONObject m = new JSONObject();
            m.put("id", id);
            m.put("object", "model");
            m.put("created", 0);
            m.put("owned_by", "qingyu");
            data.put(m);
        }
        root.put("data", data);
        writeJson(out, 200, root);
    }

    private void handleChatCompletions(Request req, OutputStream out) throws Exception {
        JSONObject body;
        try {
            body = new JSONObject(req.body == null ? "" : req.body);
        } catch (Exception e) {
            writeError(out, 400, "Request body must be a JSON object");
            return;
        }
        JSONArray messages = body.optJSONArray("messages");
        if (messages == null || messages.length() == 0) {
            writeError(out, 400, "messages is required and must not be empty");
            return;
        }

        String id = ModelManager.defaultModelId(ctx);
        String modelPath = ModelManager.resolvePath(ctx, id);
        if (modelPath == null) {
            writeError(out, 503, "No local GGUF model is selected");
            return;
        }
        if (ReplyEngine.get().isBusy()) {
            writeError(out, 503, "Local model is busy generating another reply");
            return;
        }

        boolean thinking = ModelManager.isThinking(id);
        String prompt = LocalChatPrompt.build(messages, thinking);
        if (prompt == null) {
            writeError(out, 400, "messages did not contain any usable text");
            return;
        }

        int maxTokens = body.has("max_tokens")
                ? body.optInt("max_tokens", 256)
                : body.optInt("max_completion_tokens", 256);
        maxTokens = Math.max(1, Math.min(1024, maxTokens));
        double tempValue = body.optDouble("temperature", 0.7);
        if (Double.isNaN(tempValue) || Double.isInfinite(tempValue)) tempValue = 0.7;
        float temp = (float) Math.max(0.0, Math.min(2.0, tempValue));
        boolean stream = body.optBoolean("stream", false);

        String modelId = id == null ? "qingyu" : id;
        String completionId = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "");
        long created = System.currentTimeMillis() / 1000L;

        if (stream) {
            startSse(out);
            final CountDownLatch done = new CountDownLatch(1);
            final AtomicBoolean started = new AtomicBoolean(false);
            final AtomicBoolean finished = new AtomicBoolean(false);
            final AtomicBoolean clientAlive = new AtomicBoolean(true);
            final AtomicInteger previousLength = new AtomicInteger(0);

            ReplyEngine.Listener listener = new ReplyEngine.Listener() {
                @Override
                public void onStart() {
                    if (!started.compareAndSet(false, true)) return;
                    try {
                        writeSseRole(out, completionId, created, modelId);
                    } catch (Throwable e) {
                        clientAlive.set(false);
                        ReplyEngine.get().cancel();
                    }
                }

                @Override
                public void onProgress(String fullText) {
                    if (!clientAlive.get() || !started.get()) return;
                    try {
                        int prev = previousLength.get();
                        if (fullText == null) return;
                        if (prev > fullText.length()) prev = 0;
                        String delta = fullText.substring(prev);
                        previousLength.set(fullText.length());
                        if (!delta.isEmpty()) {
                            writeSseContent(out, completionId, created, modelId, delta);
                        }
                    } catch (Throwable e) {
                        clientAlive.set(false);
                        ReplyEngine.get().cancel();
                    }
                }

                @Override
                public void onDone(String text, int code) {
                    if (!finished.compareAndSet(false, true)) return;
                    try {
                        if (!clientAlive.get()) return;
                        if (!started.get()) {
                            writeSseError(out, errorMessage(code, text));
                        } else if (code == 0) {
                            writeSseFinal(out, completionId, created, modelId);
                        } else {
                            writeSseError(out, errorMessage(code, text));
                        }
                        writeSseDone(out);
                    } catch (Throwable e) {
                        Log.w(TAG, "stream finalize failed", e);
                    } finally {
                        done.countDown();
                    }
                }
            };

            ReplyEngine.get().submit(modelPath, prompt, maxTokens, temp,
                    App.contextSize(ctx), App.threadCount(ctx), listener);
            if (!done.await(5, TimeUnit.MINUTES)) {
                ReplyEngine.get().cancel();
                Log.w(TAG, "stream timed out");
            }
            return;
        }

        final CountDownLatch done = new CountDownLatch(1);
        final AtomicReference<String> finalText = new AtomicReference<>("");
        final AtomicInteger finalCode = new AtomicInteger(-1);
        ReplyEngine.Listener listener = new ReplyEngine.Listener() {
            @Override
            public void onStart() {
            }

            @Override
            public void onProgress(String fullText) {
            }

            @Override
            public void onDone(String text, int code) {
                finalText.set(text == null ? "" : text);
                finalCode.set(code);
                done.countDown();
            }
        };

        ReplyEngine.get().submit(modelPath, prompt, maxTokens, temp,
                App.contextSize(ctx), App.threadCount(ctx), listener);
        if (!done.await(5, TimeUnit.MINUTES)) {
            ReplyEngine.get().cancel();
            writeError(out, 504, "Local generation timed out");
            return;
        }
        int code = finalCode.get();
        if (code != 0) {
            writeError(out, statusFor(code), errorMessage(code, finalText.get()));
            return;
        }

        String content = cleanText(finalText.get());
        JSONObject root = new JSONObject();
        root.put("id", completionId);
        root.put("object", "chat.completion");
        root.put("created", created);
        root.put("model", modelId);
        JSONArray choices = new JSONArray();
        JSONObject choice = new JSONObject();
        choice.put("index", 0);
        JSONObject message = new JSONObject();
        message.put("role", "assistant");
        message.put("content", content);
        choice.put("message", message);
        choice.put("finish_reason", "stop");
        choices.put(choice);
        root.put("choices", choices);
        JSONObject usage = new JSONObject();
        usage.put("prompt_tokens", 0);
        usage.put("completion_tokens", 0);
        usage.put("total_tokens", 0);
        root.put("usage", usage);
        writeJson(out, 200, root);
    }

    private static String cleanText(String s) {
        if (s == null) return "";
        return s.replace("<|im_end|>", "").replace("<|endoftext|>", "").trim();
    }

    private static String errorMessage(int code, String text) {
        switch (code) {
            case -2:
                return "上下文太长，超过本地模型可用的上下文窗口";
            case -3:
                return "生成已取消";
            case -4:
                return "本地模型正忙，请稍后重试";
            case -1:
                return text == null || text.isEmpty() ? "本地模型加载或推理失败" : text;
            default:
                return text == null || text.isEmpty() ? "本地模型返回错误 code=" + code : text;
        }
    }

    private static int statusFor(int code) {
        if (code == -2) return 400;
        if (code == -4) return 503;
        return 500;
    }

    private void writeSseRole(OutputStream out, String id, long created, String model)
            throws Exception {
        JSONObject delta = new JSONObject();
        delta.put("role", "assistant");
        writeSseChunk(out, sseRoot(id, created, model, delta, null));
    }

    private void writeSseContent(OutputStream out, String id, long created, String model, String delta)
            throws Exception {
        JSONObject d = new JSONObject();
        d.put("content", delta);
        writeSseChunk(out, sseRoot(id, created, model, d, null));
    }

    private void writeSseFinal(OutputStream out, String id, long created, String model)
            throws Exception {
        writeSseChunk(out, sseRoot(id, created, model, new JSONObject(), "stop"));
    }

    private void writeSseError(OutputStream out, String message) throws Exception {
        JSONObject error = new JSONObject();
        JSONObject inner = new JSONObject();
        inner.put("message", message);
        inner.put("type", "server_error");
        error.put("error", inner);
        writeSseChunk(out, error);
    }

    private static JSONObject sseRoot(String id, long created, String model, JSONObject delta,
                                      String finishReason) throws Exception {
        JSONObject root = new JSONObject();
        root.put("id", id);
        root.put("object", "chat.completion.chunk");
        root.put("created", created);
        root.put("model", model);
        JSONArray choices = new JSONArray();
        JSONObject choice = new JSONObject();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finishReason == null ? JSONObject.NULL : finishReason);
        choices.put(choice);
        root.put("choices", choices);
        return root;
    }

    private static void startSse(OutputStream out) throws IOException {
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/event-stream; charset=utf-8\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Transfer-Encoding: chunked\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeSseChunk(OutputStream out, JSONObject json) throws IOException {
        writeChunk(out, "data: " + json.toString() + "\n\n");
    }

    private static void writeSseDone(OutputStream out) throws IOException {
        writeChunk(out, "data: [DONE]\n\n");
        out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeChunk(OutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write(Integer.toHexString(bytes.length).getBytes(StandardCharsets.US_ASCII));
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private boolean authorized(Request req) {
        if (apiKey.isEmpty()) return true;
        String auth = req.headers.get("authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)
                && auth.substring(7).trim().equals(apiKey)) {
            return true;
        }
        String direct = req.headers.get("x-api-key");
        return direct != null && direct.trim().equals(apiKey);
    }

    private static String pathOnly(String raw) {
        int q = raw.indexOf('?');
        if (q >= 0) raw = raw.substring(0, q);
        while (raw.length() > 1 && raw.endsWith("/")) raw = raw.substring(0, raw.length() - 1);
        return raw;
    }

    private static void writeNoContent(OutputStream out) throws IOException {
        String head = "HTTP/1.1 204 No Content\r\n"
                + "Allow: GET, POST, OPTIONS\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeJson(OutputStream out, int status, JSONObject obj) throws IOException {
        byte[] body = obj.toString().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static void writeError(OutputStream out, int status, String message) throws IOException {
        JSONObject root = new JSONObject();
        JSONObject error = new JSONObject();
        try {
            error.put("message", message == null ? "error" : message);
            error.put("type", "invalid_request_error");
            root.put("error", error);
        } catch (Exception ignored) {
        }
        writeJson(out, status, root);
    }

    private static String reason(int status) {
        switch (status) {
            case 200:
                return "OK";
            case 204:
                return "No Content";
            case 400:
                return "Bad Request";
            case 401:
                return "Unauthorized";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 413:
                return "Payload Too Large";
            case 500:
                return "Internal Server Error";
            case 503:
                return "Service Unavailable";
            case 504:
                return "Gateway Timeout";
            default:
                return "Error";
        }
    }

    private static final class Request {
        final String method;
        final String path;
        final Map<String, String> headers;
        final String body;

        Request(String method, String path, Map<String, String> headers, String body) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.body = body;
        }
    }

    private static final class RequestError extends Exception {
        final int status;

        RequestError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private Request readRequest(InputStream in, OutputStream out) throws IOException, RequestError {
        String line = readLine(in);
        if (line == null || line.isEmpty()) return null;
        String[] first = line.split(" ", 3);
        if (first.length < 2) throw new RequestError(400, "Malformed request line");
        String method = first[0];
        String path = first[1];
        Map<String, String> headers = new HashMap<>();
        while (true) {
            String h = readLine(in);
            if (h == null || h.isEmpty()) break;
            int colon = h.indexOf(':');
            if (colon <= 0) throw new RequestError(400, "Malformed header");
            String name = h.substring(0, colon).trim().toLowerCase(Locale.US);
            String value = h.substring(colon + 1).trim();
            headers.put(name, value);
        }

        String expect = headers.get("expect");
        if (expect != null && expect.equalsIgnoreCase("100-continue")) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        String transfer = headers.get("transfer-encoding");
        String body;
        if (transfer != null && transfer.toLowerCase(Locale.US).contains("chunked")) {
            body = readChunkedBody(in);
        } else {
            int length = 0;
            String cl = headers.get("content-length");
            if (cl != null) {
                try {
                    length = Integer.parseInt(cl.trim());
                } catch (NumberFormatException e) {
                    throw new RequestError(400, "Invalid Content-Length");
                }
            }
            if (length < 0) length = 0;
            if (length > MAX_BODY_BYTES) throw new RequestError(413, "Request body too large");
            byte[] buf = new byte[length];
            readFully(in, buf, length);
            body = new String(buf, StandardCharsets.UTF_8);
        }
        return new Request(method, path, headers, body);
    }

    private static String readChunkedBody(InputStream in) throws IOException, RequestError {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String line = readLine(in);
            if (line == null) throw new RequestError(400, "Unexpected end of chunked body");
            int semi = line.indexOf(';');
            if (semi >= 0) line = line.substring(0, semi);
            int n;
            try {
                n = Integer.parseInt(line.trim(), 16);
            } catch (NumberFormatException e) {
                throw new RequestError(400, "Invalid chunk size");
            }
            if (n < 0) throw new RequestError(400, "Invalid chunk size");
            if (n == 0) {
                while (true) {
                    String trailer = readLine(in);
                    if (trailer == null || trailer.isEmpty()) break;
                }
                break;
            }
            if (out.size() + n > MAX_BODY_BYTES) throw new RequestError(413, "Request body too large");
            byte[] chunk = new byte[n];
            readFully(in, chunk, n);
            out.write(chunk);
            String crlf = readLine(in);
            if (crlf == null || !crlf.isEmpty()) throw new RequestError(400, "Malformed chunk terminator");
        }
        return out.toString("UTF-8");
    }

    private static void readFully(InputStream in, byte[] buf, int length) throws IOException {
        int off = 0;
        while (off < length) {
            int n = in.read(buf, off, length - off);
            if (n < 0) throw new IOException("Unexpected end of stream");
            off += n;
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') out.write(c);
            if (out.size() > MAX_LINE_BYTES) throw new IOException("Header line too long");
        }
        if (c == -1 && out.size() == 0) return null;
        return out.toString("UTF-8");
    }
}
