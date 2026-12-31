package com.kern.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Reads text nodes of the active chat window (only while the IME is focused in
 * one of the supported chat apps) and stores the latest visible conversation.
 */
public class ChatReaderService extends AccessibilityService {
    private static final String TAG = "KernA11y";

    private static volatile ChatReaderService instance;

    private static final Pattern NOISE = Pattern.compile(
            "^(\\d{1,2}[:：]\\d{2}|昨天|前天|\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}日?|" +
                    "发送|发送消息|输入消息|发消息|说点什么.*|搜索|返回|更多|表情|语音|按住.*说话|" +
                    "已读|未读|朋友圈|视频通话|语音通话|直播|看一看|搜一搜|发现|通讯录|我|微信|QQ|小红书|抖音|飞书|Soul)$");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService dbExec = Executors.newSingleThreadExecutor();
    private final Runnable doCapture = new Runnable() {
        @Override
        public void run() {
            captureNow();
        }
    };

    private ChatStore store;
    private String lastHash = "";
    private long lastCaptureAt = 0;

    public static void requestCapture() {
        ChatReaderService s = instance;
        if (s != null) s.schedule();
    }

    /** Called only by a direct user send gesture in Kern. Never searches other apps. */
    public static boolean sendMessage(String pkg, String expectedDraft) {
        ChatReaderService service = instance;
        if (service == null || !App.isTargetApp(pkg)
                || !pkg.equals(App.getActiveImePackage())) return false;
        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows == null) return false;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null || root.getPackageName() == null
                        || !pkg.contentEquals(root.getPackageName())) continue;
                List<AccessibilityNodeInfo> editors = new ArrayList<>();
                List<AccessibilityNodeInfo> senders = new ArrayList<>();
                findSendControls(root, expectedDraft, editors, senders, 0, new int[]{0});
                if (editors.size() != 1) continue;
                Rect editor = new Rect();
                editors.get(0).getBoundsInScreen(editor);
                List<AccessibilityNodeInfo> adjacent = new ArrayList<>();
                int tolerance = Math.round(72 * service.getResources().getDisplayMetrics().density);
                for (AccessibilityNodeInfo sender : senders) {
                    Rect bounds = new Rect();
                    sender.getBoundsInScreen(bounds);
                    if (Math.abs(bounds.centerY() - editor.centerY()) <= tolerance
                            && bounds.left >= editor.centerX()) adjacent.add(sender);
                }
                if (adjacent.size() == 1) {
                    return adjacent.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "send control unavailable");
        }
        return false;
    }

    private static void findSendControls(AccessibilityNodeInfo node, String draft,
                                         List<AccessibilityNodeInfo> editors,
                                         List<AccessibilityNodeInfo> senders, int depth, int[] visited) {
        if (node == null || depth > 60 || ++visited[0] > 1200 || !node.isVisibleToUser()) return;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        if (node.isEditable() && text != null && draft.equals(text.toString().trim())
                && node.isEnabled()) editors.add(node);
        String label = text == null || text.length() == 0
                ? (description == null ? "" : description.toString().trim()) : text.toString().trim();
        if (!node.isEditable() && ("发送".equals(label) || "发送消息".equals(label)
                || "Send".equalsIgnoreCase(label) || "Send message".equalsIgnoreCase(label))) {
            AccessibilityNodeInfo click = node;
            for (int i = 0; i < 3 && click != null && !click.isClickable(); i++) click = click.getParent();
            if (click != null && click.isClickable() && click.isEnabled()
                    && click.isVisibleToUser() && !senders.contains(click)) senders.add(click);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            findSendControls(node.getChild(i), draft, editors, senders, depth + 1, visited);
        }
    }

    private void schedule() {
        main.removeCallbacks(doCapture);
        main.postDelayed(doCapture, 220);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        store = new ChatStore(this);
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_SCROLLED;
            info.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                    | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            setServiceInfo(info);
        }
        Log.i(TAG, "accessibility connected");
    }

    @Override
    public void onDestroy() {
        instance = null;
        dbExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;
        String pkg = event.getPackageName().toString();
        if (!App.isTargetApp(pkg)) return;
        // Only capture while the user is actually typing in this chat with our IME.
        if (!pkg.equals(App.getActiveImePackage())) return;
        schedule();
    }

    private static final class Row {
        final String text;
        final int top;
        final int left;
        final int right;

        Row(String text, int top, int left, int right) {
            this.text = text;
            this.top = top;
            this.left = left;
            this.right = right;
        }
    }

    private void captureNow() {
        if (store == null) return;
        long now = System.currentTimeMillis();
        if (now - lastCaptureAt < 200) return;
        lastCaptureAt = now;

        final String pkg = App.getActiveImePackage();
        if (pkg == null || !App.isTargetApp(pkg)) return;

        final ArrayList<Row> rows = new ArrayList<>();
        int windowCount = 0;
        int targetWindowCount = 0;
        StringBuilder winDebug = new StringBuilder();
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                windowCount = windows.size();
                for (AccessibilityWindowInfo w : windows) {
                    if (w == null) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    CharSequence p = root == null ? null : root.getPackageName();
                    winDebug.append(w.getType()).append(':')
                            .append(p == null ? "?" : p.toString()).append(';');
                    if (root == null) continue;
                    if (p == null || !pkg.contentEquals(p)) continue;
                    if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                    targetWindowCount++;
                    collect(root, rows, 0);
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "getWindows failed", e);
        }
        // Some devices only expose the active window; try it as a fallback.
        if (rows.isEmpty()) {
            try {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    CharSequence p = root.getPackageName();
                    if (p != null && pkg.contentEquals(p)) {
                        targetWindowCount++;
                        collect(root, rows, 0);
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "active window fallback failed", e);
            }
        }
        Log.i(TAG, "capture " + pkg + " windows=" + windowCount
                + " targets=" + targetWindowCount + " rows=" + rows.size());
        App.prefs(this).edit().putString("debug_windows", winDebug.toString()).apply();
        if (rows.size() < 2) {
            setNoCaptureDebug(pkg, windowCount, targetWindowCount, rows.size());
            return;
        }

        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        if (screenWidth <= 0) screenWidth = 1080;

        // Traversal order is usually reading order. Collapse duplicates and noise.
        ArrayList<Row> cleaned = new ArrayList<>();
        String prev = null;
        for (Row r : rows) {
            String t = r.text;
            if (t.equals(prev)) continue;
            if (NOISE.matcher(t).matches()) continue;
            if (t.length() > 800) t = t.substring(0, 800);
            cleaned.add(new Row(t, r.top, r.left, r.right));
            prev = r.text;
        }
        if (cleaned.size() > 40) cleaned = new ArrayList<>(cleaned.subList(cleaned.size() - 40, cleaned.size()));

        final ArrayList<ChatStore.Msg> msgs = new ArrayList<>();
        final StringBuilder hash = new StringBuilder();
        hash.append(pkg).append('|');
        long ts = System.currentTimeMillis();
        for (Row r : cleaned) {
            int cx = (r.left + r.right) / 2;
            boolean mine = cx > (int) (screenWidth * 0.58f);
            msgs.add(new ChatStore.Msg(mine, r.text, ts));
            hash.append(mine ? '1' : '0').append(r.text).append('\n');
        }
        final String h = Integer.toHexString(hash.toString().hashCode());
        if (h.equals(lastHash)) return;
        lastHash = h;

        final String debug = buildDebug(pkg, msgs);
        final SharedPreferences p = App.prefs(this);
        p.edit().putString("debug_capture", debug)
                .putLong("debug_capture_ts", ts)
                .putInt("debug_capture_count", msgs.size())
                .putString("debug_capture_app", pkg)
                .apply();

        dbExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    store.saveSnapshot(pkg, msgs);
                } catch (Throwable e) {
                    Log.e(TAG, "saveSnapshot failed", e);
                }
                // notify only after the DB write, so the IME reads fresh context
                ImeService.onContextUpdated(pkg);
            }
        });
    }

    private void setNoCaptureDebug(String pkg, int windowCount, int targetWindowCount, int rowsCount) {
        String s = "[" + App.appLabel(pkg) + "] 未抓到可用消息"
                + "（windows=" + windowCount + ", targetRoots=" + targetWindowCount
                + ", textNodes=" + rowsCount + "）\n"
                + "请确认无障碍服务已开启，聊天窗口在前台，且该 App 的包名在无障碍配置里。";
        App.prefs(this).edit()
                .putString("debug_capture", s)
                .putLong("debug_capture_ts", System.currentTimeMillis())
                .putInt("debug_capture_count", rowsCount)
                .putString("debug_capture_app", pkg)
                .apply();
    }

    private void collect(AccessibilityNodeInfo node, List<Row> out, int depth) {
        if (node == null || depth > 80 || out.size() > 900) return;
        CharSequence txt = node.getText();
        if (txt == null || txt.length() == 0) txt = node.getContentDescription();
        if (txt != null) {
            String s = txt.toString().trim();
            if (!s.isEmpty() && s.length() < 2000) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0) {
                    boolean editable = node.isEditable();
                    CharSequence cls = node.getClassName();
                    if (cls != null && cls.toString().contains("EditText")) editable = true;
                    if (!editable) out.add(new Row(s, r.top, r.left, r.right));
                }
            }
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) collect(child, out, depth + 1);
        }
    }

    private String buildDebug(String pkg, List<ChatStore.Msg> msgs) {
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(App.appLabel(pkg)).append("] ").append(msgs.size()).append(" 条\n");
        int start = Math.max(0, msgs.size() - 16);
        for (int i = start; i < msgs.size(); i++) {
            ChatStore.Msg m = msgs.get(i);
            sb.append(m.mine ? "我：" : "对方：").append(m.text.length() > 80 ? m.text.substring(0, 80) + "…" : m.text).append('\n');
        }
        return sb.toString();
    }

    public static boolean isEnabled(Context c) {
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null || !am.isEnabled()) return false;
            List<AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            for (AccessibilityServiceInfo info : list) {
                if (info.getId() != null && info.getId().startsWith("com.kern.app/")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
