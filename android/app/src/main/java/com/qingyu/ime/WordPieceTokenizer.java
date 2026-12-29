package com.qingyu.ime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java BERT WordPiece tokenizer for Chinese chat text.
 *
 * Mirrors the HuggingFace BertTokenizer pipeline used to train the reranker:
 * clean text -> split Chinese chars -> whitespace -> optional lowercase/accents
 * -> split punctuation -> longest-match WordPiece -> [CLS] A [SEP] B [SEP].
 */
public final class WordPieceTokenizer {
    private static final int MAX_INPUT_CHARS_PER_WORD = 100;

    private final Map<String, Integer> vocab;
    private final boolean doLowerCase;
    private final int maxLength;
    private final int clsId;
    private final int sepId;
    private final int unkId;

    public static final class Encoded {
        public final long[] ids;
        public final long[] attention;
        public final long[] types;

        Encoded(long[] ids, long[] attention, long[] types) {
            this.ids = ids;
            this.attention = attention;
            this.types = types;
        }
    }

    public WordPieceTokenizer(Map<String, Integer> vocab, boolean doLowerCase, int maxLength) {
        this.vocab = vocab;
        this.doLowerCase = doLowerCase;
        this.maxLength = maxLength;
        this.clsId = id("[CLS]", 101);
        this.sepId = id("[SEP]", 102);
        this.unkId = id("[UNK]", 100);
    }

    public boolean isLowerCase() {
        return doLowerCase;
    }

    public static Map<String, Integer> loadVocab(InputStream in) throws IOException {
        Map<String, Integer> map = new HashMap<>(32000);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            int idx = 0;
            while ((line = r.readLine()) != null) {
                if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
                map.put(line, idx++);
            }
        }
        return map;
    }

    public Encoded encodePair(String textA, String textB) {
        List<String> tokensA = wordPiece(basicTokenize(textA));
        List<String> tokensB = wordPiece(basicTokenize(textB));

        int maxContent = Math.max(0, maxLength - 3);
        while (tokensA.size() + tokensB.size() > maxContent) {
            if (tokensA.size() >= tokensB.size()) {
                tokensA.remove(tokensA.size() - 1);
            } else {
                tokensB.remove(tokensB.size() - 1);
            }
        }

        int len = tokensA.size() + tokensB.size() + 3;
        long[] ids = new long[len];
        long[] att = new long[len];
        long[] types = new long[len];
        int p = 0;
        ids[p] = clsId;
        att[p] = 1;
        types[p] = 0;
        p++;
        for (String t : tokensA) {
            ids[p] = id(t, unkId);
            att[p] = 1;
            types[p] = 0;
            p++;
        }
        ids[p] = sepId;
        att[p] = 1;
        types[p] = 0;
        p++;
        for (String t : tokensB) {
            ids[p] = id(t, unkId);
            att[p] = 1;
            types[p] = 1;
            p++;
        }
        ids[p] = sepId;
        att[p] = 1;
        types[p] = 1;
        return new Encoded(ids, att, types);
    }

    private int id(String token, int fallback) {
        Integer v = vocab.get(token);
        return v != null ? v : fallback;
    }

    private List<String> basicTokenize(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String cleaned = cleanText(text);
        if (cleaned.isEmpty()) return out;

        StringBuilder spaced = new StringBuilder(cleaned.length() + 16);
        for (int i = 0; i < cleaned.length(); ) {
            int cp = cleaned.codePointAt(i);
            if (isChineseChar(cp)) {
                spaced.append(' ').appendCodePoint(cp).append(' ');
            } else {
                spaced.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }

        String[] words = spaced.toString().trim().split("\\s+");
        for (String word : words) {
            if (word.isEmpty()) continue;
            String token = word;
            if (doLowerCase) {
                token = token.toLowerCase(Locale.ROOT);
                token = stripAccents(token);
            }
            splitOnPunctuation(token, out);
        }
        return out;
    }

    private List<String> wordPiece(List<String> tokens) {
        List<String> out = new ArrayList<>();
        for (String token : tokens) {
            int[] cps = token.codePoints().toArray();
            if (cps.length == 0) continue;
            if (cps.length > MAX_INPUT_CHARS_PER_WORD) {
                out.add("[UNK]");
                continue;
            }
            List<String> pieces = new ArrayList<>();
            int start = 0;
            boolean bad = false;
            while (start < cps.length) {
                int end = cps.length;
                String found = null;
                while (start < end) {
                    String sub = new String(cps, start, end - start);
                    if (start > 0) sub = "##" + sub;
                    if (vocab.containsKey(sub)) {
                        found = sub;
                        break;
                    }
                    end--;
                }
                if (found == null) {
                    bad = true;
                    break;
                }
                pieces.add(found);
                start = end;
            }
            if (bad) out.add("[UNK]");
            else out.addAll(pieces);
        }
        return out;
    }

    private static void splitOnPunctuation(String token, List<String> out) {
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < token.length(); ) {
            int cp = token.codePointAt(i);
            if (isPunctuation(cp)) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                out.add(new String(Character.toChars(cp)));
            } else {
                current.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        if (current.length() > 0) out.add(current.toString());
    }

    private static String cleanText(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (cp == 0 || cp == 0xFFFD || isControl(cp)) {
                // drop
            } else if (isWhitespace(cp)) {
                sb.append(' ');
            } else {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private static String stripAccents(String s) {
        String nfd = Normalizer.normalize(s, Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(nfd.length());
        for (int i = 0; i < nfd.length(); ) {
            int cp = nfd.codePointAt(i);
            if (Character.getType(cp) != Character.NON_SPACING_MARK) {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private static boolean isWhitespace(int cp) {
        return cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r'
                || Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }

    private static boolean isControl(int cp) {
        if (cp == '\t' || cp == '\n' || cp == '\r') return false;
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT
                || type == Character.PRIVATE_USE || type == Character.SURROGATE
                || type == Character.UNASSIGNED;
    }

    private static boolean isChineseChar(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0x20000 && cp <= 0x2A6DF)
                || (cp >= 0x2A700 && cp <= 0x2B73F)
                || (cp >= 0x2B740 && cp <= 0x2B81F)
                || (cp >= 0x2B820 && cp <= 0x2CEAF)
                || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0x2F800 && cp <= 0x2FA1F);
    }

    private static boolean isPunctuation(int cp) {
        if ((cp >= 33 && cp <= 47) || (cp >= 58 && cp <= 64)
                || (cp >= 91 && cp <= 96) || (cp >= 123 && cp <= 126)) {
            return true;
        }
        int type = Character.getType(cp);
        return type == Character.CONNECTOR_PUNCTUATION
                || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION
                || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION;
    }
}
