package com.qingyu.ime;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.zip.GZIPInputStream;

/**
 * Tiny prefix-dictionary pinyin engine. The dictionary is sorted by pinyin and
 * loaded once at keyboard start; queries use binary search + a bounded heap.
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

    private void load() throws Exception {
        ArrayList<String> py = new ArrayList<>(360000);
        ArrayList<String> wd = new ArrayList<>(360000);
        ArrayList<Integer> fr = new ArrayList<>(360000);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(context.getAssets().open("pinyin_dict.tsv.gz")), "UTF-8"))) {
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
        if (!ready || input == null || input.isEmpty()) return Collections.emptyList();
        int start = lowerBound(input);
        final Comparator<Word> byFreq = new Comparator<Word>() {
            @Override
            public int compare(Word a, Word b) {
                int c = Integer.compare(a.freq, b.freq);
                if (c != 0) return c;
                return a.word.compareTo(b.word);
            }
        };
        PriorityQueue<Word> heap = new PriorityQueue<>(limit + 1, byFreq);
        for (int i = start; i < pinyins.length; i++) {
            String p = pinyins[i];
            if (!p.startsWith(input)) break;
            Word w = new Word(words[i], p, freqs[i]);
            if (heap.size() < limit) {
                heap.add(w);
            } else if (w.freq > heap.peek().freq) {
                heap.poll();
                heap.add(w);
            }
        }
        ArrayList<Word> out = new ArrayList<>(heap);
        Collections.sort(out, new Comparator<Word>() {
            @Override
            public int compare(Word a, Word b) {
                int c = Integer.compare(b.freq, a.freq);
                if (c != 0) return c;
                return Integer.compare(a.pinyin.length(), b.pinyin.length());
            }
        });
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
