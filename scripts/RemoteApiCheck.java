package com.kern.app;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Local fake transport: tests the production client without network or a real API key. */
public final class RemoteApiCheck {
    private static final BlockingQueue<FakeConnection> requests = new LinkedBlockingQueue<>();
    private static volatile int status = 200;
    private static volatile boolean block;
    private static volatile CountDownLatch release = new CountDownLatch(0);

    private static final class FakeConnection extends HttpURLConnection {
        final ByteArrayOutputStream request = new ByteArrayOutputStream();
        FakeConnection(URL url) { super(url); }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public OutputStream getOutputStream() { return request; }
        public int getResponseCode() { return status; }
        public InputStream getInputStream() throws IOException {
            requests.add(this);
            if (block) {
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { throw new IOException(e); }
            }
            return new ByteArrayInputStream("{\"choices\":[{\"message\":{\"content\":\"好的\\n等我一下\\n明天聊\"}}]}"
                    .getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class Result implements ReplyEngine.Listener {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        String text;
        int code;
        public void onStart() {}
        public void onProgress(String text) {}
        public void onDone(String text, int code) {
            this.text = text;
            this.code = code;
            calls.incrementAndGet();
            done.countDown();
        }
        void await() throws Exception {
            require(done.await(5, TimeUnit.SECONDS), "Callback timed out");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        try {
            URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
                protected URLConnection openConnection(URL url) { return new FakeConnection(url); }
            } : null);
            Context context = new Context();
            App.values.put(RemoteApi.BASE, "https://provider.invalid/v1/");
            App.values.put(RemoteApi.KEY, "dummy-test-key");
            App.values.put(RemoteApi.MODEL, "test-model");
            require(RemoteApi.endpoint("https://provider.invalid/v1/")
                    .equals("https://provider.invalid/v1/chat/completions"), "Trailing slash");
            require(RemoteApi.endpoint("https://provider.invalid/v1/chat/completions")
                    .equals("https://provider.invalid/v1/chat/completions"), "Full endpoint");
            for (String base : Arrays.asList("http://provider.invalid/v1", "https://key@provider.invalid/v1",
                    "https://provider.invalid/v1?key=secret", "https://provider.invalid/v1#secret", "garbage")) {
                require(RemoteApi.validationError(base, "model") != null, "Invalid URL accepted");
            }
            require(RemoteApi.validationError("https://provider.invalid/v1", "") != null, "Empty model");
            List<ChatStore.Msg> chat = Arrays.asList(new ChatStore.Msg(false, "明天吃饭吗", 0));
            List<ChatStore.Example> examples = Arrays.asList(new ChatStore.Example(
                    "[{\"mine\":false,\"text\":\"今天吃饭吗\"}]", "行，老地方见"));
            JSONArray messages = PromptBuilder.messages(chat, examples, false,
                    ReplyStyle.DEFAULT, "说话简短", "");
            require(messages.length() == 2, "System/user messages");
            require(messages.getJSONObject(1).getString("content").contains("行，老地方见"), "Memory missing");
            require(!messages.toString().contains("<|im_start|>"), "Leaked ChatML tokens");
            Result result = new Result();
            RemoteApi.submit(context, messages, result);
            result.await();
            require(result.code == 0 && PromptBuilder.parseCandidates(result.text).size() == 3, "Reply parse");
            FakeConnection connection = requests.poll(5, TimeUnit.SECONDS);
            JSONObject body = new JSONObject(connection.request.toString("UTF-8"));
            require("test-model".equals(body.getString("model")), "Model missing");
            require(body.getJSONArray("messages").length() == 2, "Messages missing");
            require(!body.toString().contains("dummy-test-key"), "Key in request body");
            require(!connection.getInstanceFollowRedirects(), "Redirects enabled");
            require("Bearer dummy-test-key".equals(connection.getRequestProperty("Authorization")), "Auth header");
            status = 401;
            Result failure = new Result();
            RemoteApi.submit(context, messages, failure);
            failure.await();
            require(failure.code == -1 && failure.text.contains("401"), "HTTP error handling");
            require(!failure.text.contains("dummy-test-key"), "Key in error");
            status = 200;
            block = true;
            release = new CountDownLatch(1);
            Result cancelled = new Result();
            RemoteApi.submit(context, messages, cancelled);
            require(requests.poll(5, TimeUnit.SECONDS) != null, "Cancelled request did not start");
            RemoteApi.cancel();
            block = false;
            release.countDown();
            Result afterCancel = new Result();
            RemoteApi.submit(context, messages, afterCancel);
            afterCancel.await();
            require(cancelled.calls.get() == 0, "Stale callback after cancellation");
            System.out.println("Remote API regression passed: requests, memory, errors and cancellation");
            System.exit(0);
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }
}
