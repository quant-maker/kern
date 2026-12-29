package com.qingyu.ime;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** Cross-language tokenizer check: Java WordPieceTokenizer vs HuggingFace tokenizer. */
public final class TokenizerCheck {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("usage: TokenizerCheck vocab.txt expected.tsv");
        }
        Map<String, Integer> vocab;
        try (FileInputStream in = new FileInputStream(args[0])) {
            vocab = WordPieceTokenizer.loadVocab(in);
        }
        Map<Boolean, WordPieceTokenizer> tokenizers = new HashMap<>();
        tokenizers.put(true, new WordPieceTokenizer(vocab, true, 512));
        tokenizers.put(false, new WordPieceTokenizer(vocab, false, 512));

        int checked = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(args[1]), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 5) throw new IllegalStateException("bad line: " + line);
                boolean lower = "1".equals(p[0]);
                String a = new String(Base64.getDecoder().decode(p[1]), StandardCharsets.UTF_8);
                String b = new String(Base64.getDecoder().decode(p[2]), StandardCharsets.UTF_8);
                String expectIds = p[3].trim();
                String expectTypes = p[4].trim();
                WordPieceTokenizer.Encoded enc = tokenizers.get(lower).encodePair(a, b);
                String actualIds = join(enc.ids);
                String actualTypes = join(enc.types);
                if (!actualIds.equals(expectIds) || !actualTypes.equals(expectTypes)) {
                    System.out.println("MISMATCH lower=" + lower);
                    System.out.println("A=" + a);
                    System.out.println("B=" + b);
                    System.out.println("expected ids  :" + expectIds);
                    System.out.println("actual ids    :" + actualIds);
                    System.out.println("expected types:" + expectTypes);
                    System.out.println("actual types  :" + actualTypes);
                    System.exit(1);
                }
                checked++;
            }
        }
        System.out.println("TOKENIZER OK " + checked);
    }

    private static String join(long[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(values[i]);
        }
        return sb.toString();
    }
}
