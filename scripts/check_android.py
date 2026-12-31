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
 public static android.content.SharedPreferences prefs(android.content.Context c) {
  return (android.content.SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
    App.class.getClassLoader(), new Class[]{android.content.SharedPreferences.class},
    (proxy, method, args) -> {
     if (method.getName().equals("getString")) return values.getOrDefault((String) args[0], (String) args[1]);
     if (method.getName().equals("getBoolean")) return Boolean.parseBoolean(values.get((String) args[0]));
     throw new UnsupportedOperationException(method.getName());
    });
 }
}
"""), write("com/kern/app/ChatStore.java", """
package com.kern.app;
public class ChatStore {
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
         *fixtures, SOURCE / "RemoteApi.java", SOURCE / "PromptBuilder.java", SOURCE / "ReplyStyle.java",
         SOURCE / "ReplyEngine.java", SOURCE / "LlamaBridge.java", ROOT / "scripts/RemoteApiCheck.java"])
    run([args.java, "-cp", runtime_cp, "com.kern.app.RemoteApiCheck"])


if __name__ == "__main__":
    main()
