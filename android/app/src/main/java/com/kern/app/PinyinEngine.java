package com.kern.app;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Pinyin dictionary plus a lightweight sentence decoder.
 *
 * The old implementation only did exact full-pinyin lookups, so a phrase such
 * as "nizaiganmane" produced nothing.  This version runs a small word lattice
 * over the input, validates each candidate word against the syllable
 * inventory, then emits phrase candidates.  It is still a heuristic decoder,
 * not a neural language model, but it supports normal multi-syllable typing.
 */
public final class PinyinEngine {
    private static final String TAG = "KernPinyin";
    private static final int MAX_PINYIN = 32;
    private static final int MAX_WORD_SYLLABLES = 6;
    private static final int WORD_VARIANTS = 12;
    private static final int BEAM = 24;
    private static final int MIN_EXACT_PRIORITY_FREQ = 300;
    private static final double SINGLE_CHAR_PENALTY = 7.0;
    private static final double CHAR_PENALTY = 3.0;
    private static final double NEG = -1e18;

    public static final class Word {
        public final String word;
        public final String pinyin;
        public final int freq;

        public Word(String word, String pinyin, int freq) {
            this.word = word;
            this.pinyin = pinyin;
            this.freq = freq;
        }
    }

    private static final class Cand {
        final String text;
        final double score;

        Cand(String text, double score) {
            this.text = text;
            this.score = score;
        }
    }

    private final Context context;
    private String[] pinyins = new String[0];
    private String[] words = new String[0];
    private int[] freqs = new int[0];
    private final Set<String> syllables = new HashSet<>();
    private final Set<String> syllablePrefixes = new HashSet<>();
    private final Map<String, List<Word>> abbreviations = new HashMap<>();
    private int maxSyllableLength = 1;
    private volatile boolean ready = false;

    public PinyinEngine(Context c) {
        this.context = c.getApplicationContext();
    }

    public boolean isReady() {
        return ready;
    }

    public void loadAsync(final Runnable onReady) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    load();
                } catch (Throwable e) {
                    Log.e(TAG, "failed to load pinyin dictionary", e);
                } finally {
                    ready = pinyins.length > 0;
                    if (onReady != null) onReady.run();
                }
            }
        }, "kern-pinyin");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /** The asset is gzip content under a non-.gz name so aapt2 does not rewrite it. */
    private static InputStream openDict(Context c) throws IOException {
        InputStream in;
        try {
            in = c.getAssets().open("pinyin_dict.bin");
        } catch (IOException e) {
            in = c.getAssets().open("pinyin_dict.tsv");
        }
        BufferedInputStream bin = new BufferedInputStream(in);
        bin.mark(2);
        int b1 = bin.read();
        int b2 = bin.read();
        bin.reset();
        if (b1 == 0x1f && b2 == 0x8b) return new GZIPInputStream(bin);
        return bin;
    }

    private void load() throws Exception {
        ArrayList<String> py = new ArrayList<>(360000);
        ArrayList<String> wd = new ArrayList<>(360000);
        ArrayList<Integer> fr = new ArrayList<>(360000);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(openDict(context), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                int t1 = line.indexOf('\t');
                if (t1 <= 0) continue;
                int t2 = line.indexOf('\t', t1 + 1);
                if (t2 <= t1) continue;
                py.add(line.substring(0, t1));
                wd.add(line.substring(t1 + 1, t2));
                try {
                    fr.add(Integer.parseInt(line.substring(t2 + 1)));
                } catch (NumberFormatException e) {
                    fr.add(1);
                }
            }
        }
        int n = py.size();
        pinyins = py.toArray(new String[n]);
        words = wd.toArray(new String[n]);
        freqs = new int[n];
        for (int i = 0; i < n; i++) freqs[i] = fr.get(i);

        syllables.clear();
        maxSyllableLength = 1;
        for (int i = 0; i < n; i++) {
            if (words[i].length() == 1 && !isStandaloneConsonant(pinyins[i])) {
                if (syllables.add(pinyins[i])) {
                    maxSyllableLength = Math.max(maxSyllableLength, pinyins[i].length());
                }
            }
        }
        for (String syllable : syllables) {
            for (int end = 1; end <= syllable.length(); end++) {
                syllablePrefixes.add(syllable.substring(0, end));
            }
        }
        // Generated from the same dictionary; bounded lists keep IME lookup cheap.
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(context.getAssets().open("pinyin_abbrev.bin")), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] fields = line.split("\t");
                if (fields.length != 3) continue;
                List<Word> list = abbreviations.get(fields[0]);
                if (list == null) {
                    list = new ArrayList<>();
                    abbreviations.put(fields[0], list);
                }
                list.add(new Word(fields[1], fields[0], Integer.parseInt(fields[2])));
            }
        }
        Log.i(TAG, "pinyin dictionary loaded: " + n + ", syllables=" + syllables.size());
    }

    private static boolean isStandaloneConsonant(String py) {
        if (py == null || py.isEmpty()) return true;
        if (py.equals("n") || py.equals("m") || py.equals("ng")
                || py.equals("hm") || py.equals("hng")) return true;
        if (py.length() == 1) return "aeiou".indexOf(py.charAt(0)) < 0;
        return false;
    }

    /**
     * Returns phrase candidates for a pinyin string.  A complete path through
     * the word lattice is favored; exact whole-input words are kept at the top
     * when they are reasonably common.
     */
    public List<Word> query(String input, final int limit) {
        if (!ready || input == null || input.isEmpty()) return Collections.emptyList();
        final String s = input.trim().toLowerCase(Locale.ROOT).replace('ü', 'v');
        if (s.isEmpty()) return Collections.emptyList();
        final int max = Math.max(1, Math.min(limit, 24));

        LinkedHashMap<String, Word> out = new LinkedHashMap<>();
        if (s.matches("h{2,32}")) {
            StringBuilder laugh = new StringBuilder();
            for (int i = 0; i < s.length(); i++) laugh.append('哈');
            out.put(laugh.toString(), new Word(laugh.toString(), s, 10000));
        }
        addWords(out, completeCandidates(s, max), max);

        // While the last syllable is unfinished, complete the whole phrase if
        // possible, then combine a decoded prefix with the unfinished syllable.
        if (out.size() < max) addWords(out, lookupPrefix(s, max), max);
        for (int split = s.length() - 1; split > 0 && out.size() < max; split--) {
            String tail = s.substring(split);
            if (!syllablePrefixes.contains(tail)) continue;
            List<Word> heads = completeCandidates(s.substring(0, split), 4);
            List<Word> tails = lookupPrefix(tail, 6);
            for (Word head : heads) {
                for (Word end : tails) {
                    if (end.word.length() != 1) continue;
                    addWords(out, Collections.singletonList(
                            new Word(head.word + end.word, s, 1)), max);
                }
            }
        }
        // A typo must not erase the already decoded prefix. Selecting it only
        // consumes that prefix, leaving the remaining spelling for correction.
        if (out.isEmpty()) {
            for (int split = s.length() - 1; split > 0; split--) {
                List<Word> prefix = completeCandidates(s.substring(0, split), max);
                if (!prefix.isEmpty()) {
                    addWords(out, prefix, max);
                    break;
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    private List<Word> completeCandidates(String s, int max) {

        List<Word> exact = lookupExact(s, WORD_VARIANTS);
        boolean exactPriority = !exact.isEmpty() && exact.get(0).freq >= MIN_EXACT_PRIORITY_FREQ;

        LinkedHashMap<String, Word> out = new LinkedHashMap<>();
        if (exactPriority) addWords(out, exact, max);

        if (!syllables.isEmpty()) {
            List<String> segments = bestSegments(s);
            if (segments != null && !segments.isEmpty()) {
                List<Cand> beam = phraseCandidates(s, segments);
                for (Cand c : beam) {
                    if (out.size() >= max) break;
                    if (!out.containsKey(c.text)) {
                        out.put(c.text, new Word(c.text, s, 1));
                    }
                }
            }
        }

        if (!exactPriority) addWords(out, exact, max);
        List<Word> shortWords = abbreviations.get(s);
        if (shortWords != null) addWords(out, shortWords, max);
        ArrayList<Word> result = new ArrayList<>(out.values());
        if (result.size() > max) return new ArrayList<>(result.subList(0, max));
        return result;
    }

    private List<Word> lookupPrefix(String prefix, int max) {
        ArrayList<Word> matches = new ArrayList<>();
        // Limit work for single-letter prefixes; top syllable completions and
        // abbreviation entries cover them without scanning tens of thousands.
        if (prefix.length() == 1) {
            for (String syllable : syllables) {
                if (syllable.startsWith(prefix)) {
                    for (Word w : lookupExact(syllable, 3)) {
                        if (w.word.length() == 1) matches.add(new Word(w.word, prefix, w.freq));
                    }
                }
            }
        } else {
            int scanned = 0;
            for (int i = lowerBound(prefix); i < pinyins.length
                    && pinyins[i].startsWith(prefix) && scanned++ < 2048; i++) {
                matches.add(new Word(words[i], prefix, freqs[i]));
            }
        }
        Collections.sort(matches, new Comparator<Word>() {
            @Override public int compare(Word a, Word b) {
                int freq = Integer.compare(b.freq, a.freq);
                return freq != 0 ? freq : a.word.compareTo(b.word);
            }
        });
        if (matches.size() > max) return new ArrayList<>(matches.subList(0, max));
        return matches;
    }

    private void addWords(LinkedHashMap<String, Word> out, List<Word> ws, int max) {
        for (Word w : ws) {
            if (out.size() >= max) break;
            if (!out.containsKey(w.word)) out.put(w.word, w);
        }
    }

    private List<Word> lookupExact(String key, int limit) {
        ArrayList<Word> out = new ArrayList<>();
        int start = lowerBound(key);
        for (int i = start; i < pinyins.length; i++) {
            if (!pinyins[i].equals(key)) break;
            out.add(new Word(words[i], pinyins[i], freqs[i]));
            if (out.size() >= limit) break;
        }
        return out;
    }

    /**
     * Small Viterbi decoder over pinyin substrings.  A segment is accepted only
     * when its pinyin can be split into exactly as many syllables as the word
     * has characters, which prevents bogus things such as splitting "ma" into
     * "m" + "a".
     */
    private List<String> bestSegments(String s) {
        int n = s.length();
        double[] best = new double[n + 1];
        int[] prev = new int[n + 1];
        String[] seg = new String[n + 1];
        for (int i = 0; i <= n; i++) {
            best[i] = NEG;
            prev[i] = -1;
            seg[i] = null;
        }
        best[0] = 0;
        HashMap<String, Integer> maskCache = new HashMap<>();

        for (int i = 0; i < n; i++) {
            if (best[i] <= NEG / 2) continue;
            int maxLen = Math.min(MAX_PINYIN, n - i);
            for (int len = 1; len <= maxLen; len++) {
                String sub = s.substring(i, i + len);
                int start = lowerBound(sub);
                if (start >= pinyins.length || !pinyins[start].equals(sub)) continue;
                int mask = syllableCountMask(sub, maskCache);
                if (mask == 0) continue;
                int taken = 0;
                int j = i + len;
                for (int k = start; k < pinyins.length && pinyins[k].equals(sub); k++) {
                    int wlen = words[k].length();
                    if (wlen < 1 || wlen > MAX_WORD_SYLLABLES) continue;
                    if ((mask & (1 << wlen)) == 0) continue;
                    double score = best[i] + edgeScore(freqs[k], wlen);
                    if (score > best[j]) {
                        best[j] = score;
                        prev[j] = i;
                        seg[j] = sub;
                    }
                    if (++taken >= WORD_VARIANTS) break;
                }
            }
        }

        if (best[n] <= NEG / 2) return null;
        ArrayList<String> rev = new ArrayList<>();
        int p = n;
        while (p > 0) {
            String py = seg[p];
            if (py == null || prev[p] < 0) return null;
            rev.add(py);
            p = prev[p];
        }
        Collections.reverse(rev);
        return rev;
    }

    private List<Cand> phraseCandidates(String s, List<String> segments) {
        ArrayList<Cand> beam = new ArrayList<>();
        beam.add(new Cand("", 0));
        HashMap<String, Integer> maskCache = new HashMap<>();
        for (String seg : segments) {
            int mask = syllableCountMask(seg, maskCache);
            ArrayList<Word> opts = new ArrayList<>();
            int start = lowerBound(seg);
            for (int k = start; k < pinyins.length && pinyins[k].equals(seg); k++) {
                int wlen = words[k].length();
                if (wlen < 1 || wlen > MAX_WORD_SYLLABLES) continue;
                if ((mask & (1 << wlen)) == 0) continue;
                opts.add(new Word(words[k], pinyins[k], freqs[k]));
                if (opts.size() >= WORD_VARIANTS) break;
            }
            if (opts.isEmpty()) return Collections.emptyList();

            ArrayList<Cand> next = new ArrayList<>();
            for (Cand c : beam) {
                for (Word w : opts) {
                    next.add(new Cand(c.text + w.word, c.score + edgeScore(w.freq, w.word.length())));
                }
            }
            sortCands(next);
            if (next.size() > BEAM) next = new ArrayList<>(next.subList(0, BEAM));
            beam = next;
        }
        sortCands(beam);
        return beam;
    }

    private static void sortCands(List<Cand> list) {
        Collections.sort(list, new Comparator<Cand>() {
            @Override
            public int compare(Cand a, Cand b) {
                return Double.compare(b.score, a.score);
            }
        });
    }

    private double edgeScore(int freq, int wordLen) {
        return Math.log(freq + 1.0)
                - (wordLen == 1 ? SINGLE_CHAR_PENALTY : 0.0)
                - CHAR_PENALTY * wordLen;
    }

    /**
     * Bit i is set when the pinyin string can be segmented into exactly i
     * syllables.  The bitmask is capped to counts 0..6 because dictionary
     * words are at most six characters.
     */
    private int syllableCountMask(String s, Map<String, Integer> cache) {
        Integer cached = cache.get(s);
        if (cached != null) return cached;
        int n = s.length();
        int[] mask = new int[n + 1];
        mask[n] = 1;
        for (int i = n - 1; i >= 0; i--) {
            int bits = 0;
            int maxLen = Math.min(maxSyllableLength, n - i);
            for (int len = 1; len <= maxLen; len++) {
                String sub = s.substring(i, i + len);
                if (syllables.contains(sub) && mask[i + len] != 0) {
                    bits |= mask[i + len] << 1;
                }
            }
            mask[i] = bits & 0x7f;
        }
        int result = mask[0];
        cache.put(s, result);
        return result;
    }

    private int lowerBound(String key) {
        int lo = 0, hi = pinyins.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (pinyins[mid].compareTo(key) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }
}
