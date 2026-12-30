package com.kern.app;

/** JNI bridge to llama.cpp (libkern_llama.so). */
public final class LlamaBridge {
    static {
        System.loadLibrary("kern_llama");
    }

    public interface TokenCallback {
        boolean onToken(String piece);
    }

    private LlamaBridge() {}

    public static native long nativeInit(String modelPath, int nCtx, int nThreads);

    public static native void nativeFree(long handle);

    public static native int nativeGenerate(long handle, String prompt, int maxTokens,
                                            float temp, float topP, int topK,
                                            float repeatPenalty, int seed, TokenCallback callback);

    public static native void nativeCancel(long handle);
}
