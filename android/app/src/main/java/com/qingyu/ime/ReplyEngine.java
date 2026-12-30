package com.qingyu.ime;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/** Owns the single llama context and serializes all generation requests. */
public final class ReplyEngine {
    public interface Listener {
        void onStart();
        void onProgress(String fullText);
        void onDone(String text, int code);
    }

    private static final ReplyEngine INSTANCE = new ReplyEngine();

    private final ExecutorService executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "qingyu-llm");
            t.setPriority(Thread.NORM_PRIORITY);
            return t;
        }
    });

    private volatile long handle = 0;
    private volatile String loadedPath = null;
    private volatile boolean busy = false;
    private volatile boolean loading = false;
    private volatile boolean cancelRequested = false;
    private volatile String error = null;

    private ReplyEngine() {}

    public static ReplyEngine get() {
        return INSTANCE;
    }

    public boolean isBusy() {
        return busy;
    }

    public String getError() {
        return error;
    }

    public boolean isLoadedFor(String modelPath) {
        return handle != 0 && modelPath != null && modelPath.equals(loadedPath);
    }

    public void cancel() {
        cancelRequested = true;
        if (loading) return; // worker checks cancelRequested before generating
        long h = handle;
        if (h != 0) {
            try {
                LlamaBridge.nativeCancel(h);
            } catch (Throwable ignored) {
            }
        }
    }

    public void reset() {
        cancel();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                synchronized (ReplyEngine.this) {
                    if (handle != 0) {
                        try {
                            LlamaBridge.nativeFree(handle);
                        } catch (Throwable ignored) {
                        }
                        handle = 0;
                        loadedPath = null;
                    }
                    error = null;
                }
            }
        });
    }

    public void submit(final String modelPath, final String prompt, final int maxTokens,
                       final float temp, final int nCtx, final int threads, final Listener listener) {
        if (busy) {
            listener.onDone("", -4);
            return;
        }
        busy = true;
        loading = true;
        cancelRequested = false;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    listener.onStart();
                    final long h = ensureLoaded(modelPath, nCtx, threads);
                    if (cancelRequested) {
                        listener.onDone("", -3);
                        return;
                    }
                    if (h == 0) {
                        listener.onDone(error != null ? error : "模型加载失败", -1);
                        return;
                    }
                    final StringBuilder sb = new StringBuilder();
                    int seed = (int) (System.currentTimeMillis() & 0x7fffffff);
                    int code = LlamaBridge.nativeGenerate(h, prompt, maxTokens, temp, 0.9f, 40, 1.12f, seed,
                            new LlamaBridge.TokenCallback() {
                                @Override
                                public boolean onToken(String piece) {
                                    if (cancelRequested) return false;
                                    sb.append(piece);
                                    listener.onProgress(sb.toString());
                                    return true;
                                }
                            });
                    listener.onDone(sb.toString(), cancelRequested ? -3 : code);
                } catch (Throwable t) {
                    error = "推理异常: " + t.getMessage();
                    listener.onDone(error, -1);
                } finally {
                    loading = false;
                    busy = false;
                }
            }
        });
    }

    private synchronized long ensureLoaded(String modelPath, int nCtx, int threads) {
        if (handle != 0 && modelPath.equals(loadedPath)) return handle;
        if (handle != 0) {
            try {
                LlamaBridge.nativeFree(handle);
            } catch (Throwable ignored) {
            }
            handle = 0;
            loadedPath = null;
        }
        error = null;
        try {
            handle = LlamaBridge.nativeInit(modelPath, nCtx, threads);
        } catch (Throwable t) {
            error = "无法加载本地推理库: " + t.getMessage();
            handle = 0;
        }
        if (handle != 0) loadedPath = modelPath;
        else if (error == null) error = "模型加载失败，请检查 GGUF 文件是否完整";
        return handle;
    }
}
