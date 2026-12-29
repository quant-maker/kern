package com.qingyu.ime;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.FileInputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * JVM check for the same ONNX Runtime Java API used by Reranker on Android.
 * Uses the real exported reranker.onnx + the app's pure-Java tokenizer.
 */
public final class OnnxJavaCheck {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("usage: OnnxJavaCheck model.onnx vocab.txt");
        Map<String, Integer> vocab;
        try (FileInputStream in = new FileInputStream(args[1])) {
            vocab = WordPieceTokenizer.loadVocab(in);
        }
        WordPieceTokenizer tokenizer = new WordPieceTokenizer(vocab, true, 512);
        String context = "对方：今晚有空吗？\n我：有啊，怎么了";
        String[] candidates = {"可以，几点？", "我看看安排", "今晚可能不行"};

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (OrtSession session = env.createSession(args[0], new OrtSession.SessionOptions())) {
            boolean hasTypes = session.getInputNames().contains("token_type_ids");
            System.out.println("java onnx inputs: " + session.getInputNames());
            for (String candidate : candidates) {
                WordPieceTokenizer.Encoded enc = tokenizer.encodePair(context, candidate);
                long[][] ids = {enc.ids};
                long[][] mask = {enc.attention};
                long[][] types = {enc.types};
                try (OnnxTensor idsT = OnnxTensor.createTensor(env, ids);
                     OnnxTensor maskT = OnnxTensor.createTensor(env, mask);
                     OnnxTensor typesT = OnnxTensor.createTensor(env, types)) {
                    HashMap<String, OnnxTensor> inputs = new HashMap<>();
                    inputs.put("input_ids", idsT);
                    inputs.put("attention_mask", maskT);
                    if (hasTypes) inputs.put("token_type_ids", typesT);
                    try (OrtSession.Result result = session.run(inputs)) {
                        Object value = null;
                        for (Map.Entry<String, OnnxValue> e : result) {
                            value = ((OnnxTensor) e.getValue()).getValue();
                            break;
                        }
                        float score = extract(value);
                        if (Float.isNaN(score)) {
                            System.out.println("bad output type: " + (value == null ? "null" : value.getClass()));
                            System.exit(1);
                        }
                        System.out.println("candidate=" + candidate + " score=" + score);
                    }
                }
            }
            System.out.println("ONNX JAVA OK");
        }
    }

    private static float extract(Object obj) {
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
