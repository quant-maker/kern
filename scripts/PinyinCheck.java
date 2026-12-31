package com.kern.app;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Uses the shipping dictionary and decoder, never a reimplemented decoder. */
public final class PinyinCheck {
    private static void contains(PinyinEngine engine, String input, String wanted) {
        List<PinyinEngine.Word> words = engine.query(input, 24);
        for (PinyinEngine.Word word : words) if (wanted.equals(word.word)) return;
        throw new AssertionError(input + " missing " + wanted);
    }

    public static void main(String[] args) throws Exception {
        PinyinEngine engine = new PinyinEngine(new android.content.Context());
        CountDownLatch loaded = new CountDownLatch(1);
        engine.loadAsync(() -> loaded.countDown());
        if (!loaded.await(15, TimeUnit.SECONDS) || !engine.isReady()) {
            throw new AssertionError("Dictionary did not load");
        }
        contains(engine, "hhhh", "哈哈哈哈");
        contains(engine, "HHHH", "哈哈哈哈");
        contains(engine, "haha", "哈哈");
        contains(engine, "nihao", "你好");
        contains(engine, "nh", "你好");
        contains(engine, "nizaiganmane", "你在干嘛呢");
        String[] phrases = {"nihao", "nizaiganmane", "jintianwan shangchishenme".replace(" ", ""),
                "wozaishangban", "hhhh", "xiexie", "zhongguo", "nihaozzzz"};
        int checks = 0;
        long start = System.nanoTime();
        for (String phrase : phrases) {
            for (int i = 1; i <= phrase.length(); i++) {
                String input = phrase.substring(0, i);
                List<PinyinEngine.Word> candidates = engine.query(input, 16);
                if (candidates.isEmpty()) throw new AssertionError("Candidates vanished for " + input);
                for (PinyinEngine.Word word : candidates) {
                    if (!input.startsWith(word.pinyin) || word.word.isEmpty()) {
                        throw new AssertionError("Invalid consumed prefix: " + input + " / " + word.pinyin);
                    }
                }
                checks++;
            }
        }
        List<PinyinEngine.Word> typo = engine.query("nihaozzzz", 16);
        if (typo.get(0).pinyin.length() >= "nihaozzzz".length()) {
            throw new AssertionError("Prefix fallback discarded the unfinished spelling");
        }
        if (!engine.query(null, 16).isEmpty() || !engine.query("", 16).isEmpty()) {
            throw new AssertionError("Empty input");
        }
        System.out.println("Pinyin regression passed: " + checks + " incremental inputs, "
                + ((System.nanoTime() - start) / 1000000) + " ms total");
    }
}
