package com.kern.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import java.io.File;

/** Two built-in GGUF choices (China-friendly ModelScope downloads) plus imported files. */
public final class ModelManager {
    public static final class Model {
        public final String id;
        public final String name;
        public final String fileName;
        public final String url;
        public final String fallbackUrl;
        public final long sizeMb;
        public final boolean thinking;
        public final boolean builtIn;

        Model(String id, String name, String fileName, String url, String fallbackUrl,
              long sizeMb, boolean thinking, boolean builtIn) {
            this.id = id;
            this.name = name;
            this.fileName = fileName;
            this.url = url;
            this.fallbackUrl = fallbackUrl;
            this.sizeMb = sizeMb;
            this.thinking = thinking;
            this.builtIn = builtIn;
        }
    }

    private static final String MS = "https://www.modelscope.cn/api/v1/models/unsloth/";
    private static final String HF = "https://huggingface.co/unsloth/";
    private static final String Q4 = "/repo?Revision=master&FilePath=";
    private static final String RESOLVE = "/resolve/main/";

    public static final Model[] BUILTIN = {
            new Model("qwen3-4b-2507",
                    "Qwen3-4B-Instruct-2507 · Q4_K_M",
                    "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                    MS + "Qwen3-4B-Instruct-2507-GGUF" + Q4 + "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                    HF + "Qwen3-4B-Instruct-2507-GGUF" + RESOLVE + "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                    2382, false, true),
            new Model("qwen3-1.7b",
                    "Qwen3-1.7B · Q4_K_M（更快、更省电）",
                    "Qwen3-1.7B-Q4_K_M.gguf",
                    MS + "Qwen3-1.7B-GGUF" + Q4 + "Qwen3-1.7B-Q4_K_M.gguf",
                    HF + "Qwen3-1.7B-GGUF" + RESOLVE + "Qwen3-1.7B-Q4_K_M.gguf",
                    1056, true, true)
    };

    private ModelManager() {}

    public static File fileFor(Context c, Model m) {
        return new File(App.modelsDir(c), m.fileName);
    }

    /** A file only counts once it is large enough to not be a failed/partial download. */
    public static boolean isReady(Context c, Model m) {
        File f = fileFor(c, m);
        if (!f.isFile()) return false;
        if (m.builtIn) {
            return f.length() > m.sizeMb * 1024L * 1024L * 9L / 10L;
        }
        return f.length() > 1024L * 1024L;
    }

    public static java.util.List<Model> allModels(Context c) {
        java.util.ArrayList<Model> out = new java.util.ArrayList<>();
        for (Model m : BUILTIN) {
            if (isReady(c, m)) out.add(m);
        }
        // imported GGUF files
        File[] files = App.modelsDir(c).listFiles();
        if (files != null) {
            java.util.Set<String> known = new java.util.HashSet<>();
            for (Model m : BUILTIN) known.add(m.fileName);
            for (File f : files) {
                if (!f.isFile() || known.contains(f.getName())) continue;
                if (!f.getName().toLowerCase().endsWith(".gguf")) continue;
                String id = "file:" + f.getName();
                out.add(new Model(id, f.getName(), f.getName(), null, null,
                        Math.max(1, f.length() / (1024 * 1024)), isThinkingFileName(f.getName()), false));
            }
        }
        return out;
    }

    public static Model find(Context c, String id) {
        if (id == null) return null;
        for (Model m : allModels(c)) if (m.id.equals(id)) return m;
        return null;
    }

    public static String defaultModelId(Context c) {
        SharedPreferences p = App.prefs(c);
        String id = p.getString("model_id", "");
        if (resolvePath(c, id) != null) return id;
        for (Model m : BUILTIN) {
            if (isReady(c, m)) return m.id;
        }
        for (Model m : allModels(c)) return m.id;
        return "";
    }

    public static void setDefault(Context c, String id) {
        App.prefs(c).edit().putString("model_id", id).apply();
    }

    public static String resolvePath(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        if (id.startsWith("file:")) {
            File f = new File(App.modelsDir(c), id.substring(5));
            return f.isFile() ? f.getAbsolutePath() : null;
        }
        for (Model m : BUILTIN) {
            if (m.id.equals(id)) {
                File f = fileFor(c, m);
                return isReady(c, m) ? f.getAbsolutePath() : null;
            }
        }
        return null;
    }

    public static boolean isThinking(String idOrPath) {
        if (idOrPath == null) return false;
        if (idOrPath.endsWith(".gguf")) return isThinkingFileName(idOrPath);
        return "qwen3-1.7b".equals(idOrPath);
    }

    private static boolean isThinkingFileName(String name) {
        String l = name.toLowerCase();
        if (l.contains("2507") || l.contains("instruct")) return false;
        return l.contains("qwen3");
    }

    public static long downloadId(Context c, Model m) {
        return App.prefs(c).getLong("dl_" + m.id, -1);
    }

    public static int downloadStatus(Context c, Model m) {
        long id = downloadId(c, m);
        if (id < 0) return -1;
        android.app.DownloadManager dm = (android.app.DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) return -1;
        android.database.Cursor cur = null;
        try {
            cur = dm.query(new android.app.DownloadManager.Query().setFilterById(id));
            if (cur != null && cur.moveToFirst()) {
                return cur.getInt(cur.getColumnIndex(android.app.DownloadManager.COLUMN_STATUS));
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return -1;
    }

    /** @return null on success, otherwise an error message. */
    public static String download(Context c, Model m) {
        if (m.url == null) return "这个模型没有下载地址";
        File f = fileFor(c, m);
        if (isReady(c, m)) return null;
        if (f.isFile()) f.delete();
        android.app.DownloadManager dm = (android.app.DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) return "系统下载服务不可用";
        try {
            long old = downloadId(c, m);
            if (old >= 0) {
                try { dm.remove(old); } catch (Throwable ignored) {}
            }
            android.app.DownloadManager.Request req = new android.app.DownloadManager.Request(android.net.Uri.parse(m.url));
            req.setTitle("Kern · " + m.name);
            req.setDescription(m.sizeMb + " MB · 下载完成后在设置里点「使用」");
            req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(c, Environment.DIRECTORY_DOWNLOADS, "models/" + m.fileName);
            req.setMimeType("application/octet-stream");
            req.setAllowedOverMetered(true);
            req.setAllowedOverRoaming(false);
            long id = dm.enqueue(req);
            App.prefs(c).edit().putLong("dl_" + m.id, id).putString("dl_url_" + m.id, m.url).apply();
            return null;
        } catch (Throwable e) {
            return "发起下载失败: " + e.getMessage();
        }
    }

    public static void delete(Context c, Model m) {
        File f = fileFor(c, m);
        if (f.exists()) f.delete();
        String cur = App.prefs(c).getString("model_id", "");
        if (m.id.equals(cur)) App.prefs(c).edit().remove("model_id").apply();
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024L * 1024L) return (bytes / 1024) + " KB";
        return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
