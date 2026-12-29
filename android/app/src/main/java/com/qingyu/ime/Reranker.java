package com.qingyu.ime;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * Optional 30M cross-encoder reranker.
 *
 * Input: the same context JSON used to generate the 3 candidates + one
 * candidate. The ONNX model (training/train_reranker.py --export-onnx) returns
 * logits[1,2]; ranking score = logit[1] - logit[0].
 *
 * The model file is imported by the user as models/reranker.onnx. If anything
 * fails, rank() returns the original candidates, so the base IME keeps working.
 */
public final class Reranker {
    private static final String TAG = "QingyuRerank";
    public static final String FILE_NAME = "reranker.onnx";
    public static final String PREF_ENABLED = "reranker_enabled";
    public static final String PREF_LOWERCASE = "reranker_lowercase";
    private static final Object LOCK = new Object();

    private static OrtSession session;
    private static String loadedPath;
    private static WordPieceTokenizer tokenizer;
    private static boolean hasTokenTypeIds;
    private static volatile String lastError;

    private Reranker() {}

    public static String modelPath(Context c) {
        return new File(App.modelsDir(c), FILE_NAME).getAbsolutePath();
    }

    public static boolean hasModel(Context c) {
        return new File(modelPath(c)).isFile();
    }

    public static boolean isEnabled(Context c) {
        return App.prefs(c).getBoolean(PREF_ENABLED, false) && hasModel(c);
    }

    public static boolean isLowercase(Context c) {
        return App.prefs(c).getBoolean(PREF_LOWERCASE, true);
    }

    public static String lastError() {
        return lastError;
    }

    public static void reset() {
        synchronized (LOCK) {
            closeSession();
            tokenizer = null;
            lastError = null;
            hasTokenTypeIds = false;
        }
    }

    private static void closeSession() {
        if (session != null) {
            try {
                session.close();
            } catch (Throwable ignored) {
            }
        }
        session = null;
        loadedPath = null;
    }

    private static boolean ensure(Context c) {
        String path = modelPath(c);
        boolean lower = isLowercase(c);
        if (!new File(path).isFile()) {
            lastError = "未找到 reranker.onnx";
            return false;
        }
        if (session != null && path.equals(loadedPath) && tokenizer != null
                && tokenizer.isLowerCase() == lower) {
            return true;
        }
        closeSession();
        try {
            if (tokenizer == null || tokenizer.isLowerCase() != lower) {
                InputStream in = c.getAssets().open("bert_vocab.txt");
                try {
                    tokenizer = new WordPieceTokenizer(WordPieceTokenizer.loadVocab(in), lower, 512);
                } finally {
                    in.close();
                }
            }
            OrtEnvironment env = OrtEnvironment.getEnvironment();
            session = env.createSession(path, new OrtSession.SessionOptions());
            hasTokenTypeIds = session.getInputNames().contains("token_type_ids");
            loadedPath = path;
            lastError = null;
            Log.i(TAG, "reranker loaded, token_type_ids=" + hasTokenTypeIds + ", lowercase=" + lower);
            return true;
        } catch (Throwable e) {
            lastError = "重排模型加载失败: " + e.getMessage();
            Log.e(TAG, "load reranker failed", e);
            closeSession();
            return false;
        }
    }

    /** Reorder candidates by reranker score. On any problem, returns the input list. */
    public static List<String> rank(Context c, String contextJson, List<String> candidates) {
        if (candidates == null || candidates.size() < 2) return candidates;
        synchronized (LOCK) {
            if (!ensure(c)) return candidates;
            String context = buildContext(contextJson);
            if (context.isEmpty()) return candidates;
            try {
                ArrayList<Scored> scored = new ArrayList<>();
                for (int i = 0; i < candidates.size(); i++) {
                    String text = normalize(candidates.get(i));
                    if (text.isEmpty()) continue;
                    float score = scoreLocked(context, text);
                    scored.add(new Scored(text, score, i));
                }
                if (scored.size() < 2) return candidates;
                Collections.sort(scored, new Comparator<Scored>() {
                    @Override
                    public int compare(Scored a, Scored b) {
                        int r = Float.compare(b.score, a.score);
                        if (r != 0) return r;
                        return Integer.compare(a.index, b.index);
                    }
                });
                ArrayList<String> out = new ArrayList<>();
                for (Scored s : scored) out.add(s.text);
                return out;
            } catch (Throwable e) {
                lastError = "重排失败: " + e.getMessage();
                Log.e(TAG, "rank failed", e);
                return candidates;
            }
        }
    }

    private static float scoreLocked(String context, String candidate) throws Exception {
        WordPieceTokenizer.Encoded enc = tokenizer.encodePair(context, candidate);
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        long[][] ids = new long[][]{enc.ids};
        long[][] mask = new long[][]{enc.attention};
        long[][] types = new long[][]{enc.types};
        try (OnnxTensor idsT = OnnxTensor.createTensor(env, ids);
             OnnxTensor maskT = OnnxTensor.createTensor(env, mask);
             OnnxTensor typesT = OnnxTensor.createTensor(env, types)) {
            HashMap<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", idsT);
            inputs.put("attention_mask", maskT);
            if (hasTokenTypeIds) inputs.put("token_type_ids", typesT);
            try (OrtSession.Result result = session.run(inputs)) {
                OnnxValue value = null;
                for (Map.Entry<String, OnnxValue> entry : result) {
                    value = entry.getValue();
                    break;
                }
                if (value == null) return Float.NaN;
                Object obj = ((OnnxTensor) value).getValue();
                if (obj instanceof float[][]) {
                    float[][] a = (float[][]) obj;
                    if (a.length > 0 && a[0].length >= 2) return a[0][1] - a[0][0];
                } else if (obj instanceof float[][][]) {
                    float[][][] a = (float[][][]) obj;
                    if (a.length > 0 && a[0].length > 0 && a[0][0].length >= 2) {
                        return a[0][0][1] - a[0][0][0];
                    }
                } else if (obj instanceof float[]) {
                    float[] a = (float[]) obj;
                    if (a.length >= 2) return a[1] - a[0];
                }
                return Float.NaN;
            }
        }
    }

    /** Same context formatting as training/prepare_reranker_data.make_context. */
    public static String buildContext(String contextJson) {
        if (contextJson == null || contextJson.isEmpty()) return "";
        try {
            JSONArray arr = new JSONArray(contextJson);
            int start = Math.max(0, arr.length() - 14);
            ArrayList<String> lines = new ArrayList<>();
            for (int i = start; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String text = normalize(o.optString("text"));
                if (text.isEmpty()) continue;
                if (text.length() > 200) text = text.substring(0, 200) + "…";
                lines.add((o.optBoolean("mine") ? "我：" : "对方：") + text);
            }
            String ctx = join(lines, "\n");
            if (ctx.length() > 600) ctx = ctx.substring(ctx.length() - 600);
            return ctx;
        } catch (Throwable e) {
            return "";
        }
    }

    private static String normalize(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String join(List<String> lines, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    private static final class Scored {
        final String text;
        final float score;
        final int index;

        Scored(String text, float score, int index) {
            this.text = text;
            this.score = score;
            this.index = index;
        }
    }
}
