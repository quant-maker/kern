"""Compile Java against Android/ONNX APIs and run the real pinyin regression.

Supply --javac and --java when the JDK is not on PATH. API jars are read from
.bootstrap/check/android.jar, onnx.jar and json.jar (or explicit jar flags).
No device, native model, account or third-party API key is used.
"""
import argparse
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CHECK = ROOT / ".bootstrap/check"
SOURCE = ROOT / "android/app/src/main/java/com/kern/app"


def write(name, content):
    path = CHECK / "src" / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")
    return str(path)


def run(args):
    subprocess.run([str(a) for a in args], cwd=ROOT, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--javac", default="javac")
    parser.add_argument("--java", default="java")
    parser.add_argument("--ecj", help="Optional ECJ jar when the installed JDK is older than 17")
    parser.add_argument("--android-jar", default=str(CHECK / "android.jar"))
    parser.add_argument("--onnx-jar", default=str(CHECK / "onnx.jar"))
    parser.add_argument("--json-jar", default=str(CHECK / "json.jar"))
    args = parser.parse_args()
    import os
    android_jar = args.android_jar
    if args.ecj:
        # Android ships java.* stubs too; ECJ on a modular host JDK needs its
        # own java.base rather than duplicate packages on the classpath.
        import zipfile
        filtered = CHECK / "android-api.jar"
        with zipfile.ZipFile(android_jar) as source, zipfile.ZipFile(filtered, "w") as target:
            for name in source.namelist():
                if not name.startswith(("java/", "javax/", "org/xml/", "org/w3c/")):
                    target.writestr(name, source.read(name))
        android_jar = str(filtered)
    resources = {}
    for path in SOURCE.glob("*.java"):
        for kind, name in re.findall(r"(?<![\w.])R\.(\w+)\.(\w+)", path.read_text(encoding="utf-8")):
            resources.setdefault(kind, set()).add(name)
    fields = ["package com.kern.app; public class R {"]
    for kind, names in resources.items():
        fields.append("public static class " + kind + " {")
        fields.extend(f"public static final int {name} = {i};" for i, name in enumerate(sorted(names), 1))
        fields.append("}")
    fields.append("}")
    r_java = write("com/kern/app/R.java", "\n".join(fields))
    (CHECK / "classes").mkdir(parents=True, exist_ok=True)
    compiler = [args.java, "-jar", args.ecj, "-17", "-nowarn"] if args.ecj else [args.javac]
    run([*compiler, "-encoding", "UTF-8", "-cp", os.pathsep.join([android_jar, args.onnx_jar]),
         "-d", CHECK / "classes", r_java, *sorted(SOURCE.glob("*.java"))])
    print("All Android Java sources compiled", flush=True)

    stubs = [write("android/content/Context.java", """
package android.content;
public class Context {
 public Context getApplicationContext() { return this; }
 public android.content.res.AssetManager getAssets() { return new android.content.res.AssetManager(); }
}
"""), write("android/content/res/AssetManager.java", """
package android.content.res;
public class AssetManager {
 public java.io.InputStream open(String name) throws java.io.IOException {
  return new java.io.FileInputStream("android/app/src/main/assets/" + name);
 }
}
"""), write("android/util/Log.java", """
package android.util;
public class Log {
 public static int i(String a, String b) { return 0; }
 public static int e(String a, String b, Throwable t) { throw new AssertionError(b, t); }
}
""")]
    regression = ROOT / "scripts/PinyinCheck.java"
    (CHECK / "test-classes").mkdir(exist_ok=True)
    run([args.javac, "-encoding", "UTF-8", "-d", CHECK / "test-classes", *stubs,
         SOURCE / "PinyinEngine.java", regression])
    run([args.java, "-cp", CHECK / "test-classes", "com.kern.app.PinyinCheck"])
    fixtures = [write("com/kern/app/App.java", """
package com.kern.app;
public class App {
 public static final java.util.Map<String, String> values = new java.util.HashMap<>();
 public static boolean isTargetApp(String app) { return "com.tencent.mm".equals(app) || "com.tencent.mobileqq".equals(app); }
 public static String appLabel(String app) { return app; }
 public static android.content.SharedPreferences prefs(android.content.Context c) {
  android.content.SharedPreferences.Editor editor = (android.content.SharedPreferences.Editor)
    java.lang.reflect.Proxy.newProxyInstance(App.class.getClassLoader(), new Class[]{android.content.SharedPreferences.Editor.class},
    (proxy, method, args) -> {
     if (method.getName().equals("putString")) { values.put((String) args[0], (String) args[1]); return proxy; }
     if (method.getName().equals("putBoolean")) { values.put((String) args[0], String.valueOf(args[1])); return proxy; }
     if (method.getName().equals("remove")) { values.remove((String) args[0]); return proxy; }
     if (method.getName().equals("apply")) return null;
     if (method.getName().equals("commit")) return true;
     throw new UnsupportedOperationException(method.getName());
    });
  return (android.content.SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
    App.class.getClassLoader(), new Class[]{android.content.SharedPreferences.class},
    (proxy, method, args) -> {
     if (method.getName().equals("getString")) return values.getOrDefault((String) args[0], (String) args[1]);
     if (method.getName().equals("getBoolean")) return Boolean.parseBoolean(values.get((String) args[0]));
     if (method.getName().equals("contains")) return values.containsKey((String) args[0]);
     if (method.getName().equals("getAll")) return new java.util.HashMap<>(values);
     if (method.getName().equals("edit")) return editor;
     throw new UnsupportedOperationException(method.getName());
    });
 }
}
"""), write("com/kern/app/ChatStore.java", """
package com.kern.app;
public class ChatStore {
 private final java.util.Map<String, java.util.List<Msg>> snapshots = new java.util.HashMap<>();
 public java.util.List<Msg> getSnapshot(String key) {
  return new java.util.ArrayList<>(snapshots.getOrDefault(key, new java.util.ArrayList<>()));
 }
 public void saveSnapshot(String key, java.util.List<Msg> msgs) { snapshots.put(key, new java.util.ArrayList<>(msgs)); }
 public static String snapshotJson(java.util.List<Msg> msgs) {
  org.json.JSONArray array = new org.json.JSONArray();
  for (Msg msg : msgs) array.put(new org.json.JSONObject().put("mine", msg.mine).put("text", msg.text));
  return array.toString();
 }
 public static class Msg {
  public final boolean mine; public final String text; public final long ts;
  public Msg(boolean m, String t, long s) { mine=m; text=t; ts=s; }
 }
 public static class Example {
  public final String contextJson, reply;
  public Example(String c, String r) { contextJson=c; reply=r; }
 }
}
""")]
    runtime_cp = os.pathsep.join([str(CHECK / "test-classes"), args.json_jar, args.android_jar])
    run([args.javac, "-encoding", "UTF-8", "-cp", runtime_cp, "-d", CHECK / "test-classes",
         *fixtures, SOURCE / "RemoteApi.java", SOURCE / "ApiProfiles.java", SOURCE / "PromptBuilder.java", SOURCE / "ReplyStyle.java",
         SOURCE / "ReplyEngine.java", SOURCE / "LlamaBridge.java", ROOT / "scripts/RemoteApiCheck.java"])
    run([args.java, "-cp", runtime_cp, "com.kern.app.RemoteApiCheck"])
    run([args.javac, "-encoding", "UTF-8", "-cp", runtime_cp, "-d", CHECK / "test-classes",
         ROOT / "scripts/ApiProfileCheck.java"])
    run([args.java, "-cp", runtime_cp, "com.kern.app.ApiProfileCheck"])
    run([args.javac, "-encoding", "UTF-8", "-cp", runtime_cp, "-d", CHECK / "test-classes",
         SOURCE / "ConversationContext.java", SOURCE / "ClipboardContext.java", ROOT / "scripts/ConversationCheck.java"])
    run([args.java, "-cp", runtime_cp, "com.kern.app.ConversationCheck"])
    run([args.javac, "-encoding", "UTF-8", "-d", CHECK / "test-classes",
         SOURCE / "ReplyDraftTracker.java", ROOT / "scripts/ReplyDraftCheck.java"])
    run([args.java, "-cp", CHECK / "test-classes", "com.kern.app.ReplyDraftCheck"])
    run([args.javac, "-encoding", "UTF-8", "-d", CHECK / "test-classes",
         SOURCE / "SendControlPolicy.java", ROOT / "scripts/SendControlCheck.java"])
    run([args.java, "-cp", CHECK / "test-classes", "com.kern.app.SendControlCheck"])
    # Use the actual database record serializers, not the conversation fixture.
    (CHECK / "export-classes").mkdir(exist_ok=True)
    export_cp = os.pathsep.join([str(CHECK / "export-classes"), args.json_jar, args.android_jar])
    run([args.javac, "-encoding", "UTF-8", "-cp", export_cp, "-d", CHECK / "export-classes",
         SOURCE / "ChatStore.java", SOURCE / "ExportSnapshot.java", ROOT / "scripts/ExportCheck.java"])
    run([args.java, "-cp", export_cp, "com.kern.app.ExportCheck", CHECK])


if __name__ == "__main__":
    main()
