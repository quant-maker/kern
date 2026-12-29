package com.qingyu.ime;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Tiny pinyin word dictionary. Entries are keyed by the full pinyin of a word,
 * sorted by pinyin then frequency; queries are exact lookups (binary search).
 */
public final class PinyinEngine {
    private static final String TAG = "QingyuPinyin";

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

    private final Context context;
    private String[] pinyins = new String[0];
    private String[] words = new String[0];
    private int[] freqs = new int[0];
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
        }, "qingyu-pinyin");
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
        Log.i(TAG, "pinyin dictionary loaded: " + n);
    }

    public List<Word> query(String input, final int limit) {
        if (!ready || input == null || input.isEmpty()) return java.util.Collections.emptyList();
        ArrayList<Word> out = new ArrayList<>();
        int start = lowerBound(input);
        for (int i = start; i < pinyins.length; i++) {
            if (!pinyins[i].equals(input)) break;
            out.add(new Word(words[i], pinyins[i], freqs[i]));
            if (out.size() >= limit) break;
        }
        return out;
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
