package com.qingyu.ime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

public final class App {
    public static final String PREFS = "qingyu";
    public static final String TAG = "Qingyu";

    private static final Map<String, String> LABELS = new HashMap<>();
    static {
        LABELS.put("com.tencent.mm", "微信");
        LABELS.put("com.tencent.mobileqq", "QQ");
        LABELS.put("com.xingin.xhs", "小红书");
        LABELS.put("com.ss.android.ugc.aweme", "抖音");
        LABELS.put("com.ss.android.lark", "飞书");
        LABELS.put("cn.soulapp.android", "Soul");
    }

    private static volatile String activeImePackage = null;

    private App() {}

    public static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static File modelsDir(Context c) {
        File base = c.getApplicationContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        File d = new File(base, "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static String appLabel(String pkg) {
        if (pkg == null) return "";
        String l = LABELS.get(pkg);
        return l != null ? l : pkg;
    }

    public static boolean isTargetApp(String pkg) {
        return pkg != null && LABELS.containsKey(pkg);
    }

    public static void setActiveImePackage(String pkg) {
        activeImePackage = pkg;
    }

    public static String getActiveImePackage() {
        return activeImePackage;
    }

    public static boolean autoSuggest(Context c) {
        return prefs(c).getBoolean("auto_suggest", true);
    }

    public static int threadCount(Context c) {
        int n = prefs(c).getInt("threads", 6);
        return Math.max(1, Math.min(8, n));
    }

    public static int contextSize(Context c) {
        return 2048;
    }
}
