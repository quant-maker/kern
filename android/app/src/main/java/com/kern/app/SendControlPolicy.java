package com.kern.app;

import java.util.Locale;

/** Host-app send control recognition, independent of any package's obfuscated IDs. */
public final class SendControlPolicy {
    private SendControlPolicy() {}

    public static boolean matches(String label, String description, String id) {
        String pattern = "(?i)(?:发送|发送消息|send|send message)(?:\\s*\\([^)]*\\)|\\s*（[^）]*）)?";
        if (label != null && label.trim().matches(pattern)) return true;
        if (description != null && description.trim().matches(pattern)) return true;
        return id != null && id.toLowerCase(Locale.ROOT).matches(
                ".*:id/(?:send|send_btn|btn_send|send_button|button_send|chat_send|message_send|msg_send)(?:_button|_btn)?");
    }

    public static boolean adjacent(int editorLeft, int editorTop, int editorRight, int editorBottom,
                                   int sendLeft, int sendTop, int sendRight, int sendBottom,
                                   int screenWidth) {
        return editorRight > editorLeft && editorBottom > editorTop && sendRight > sendLeft
                && sendBottom > sendTop && sendBottom > editorTop
                && sendTop < editorBottom && sendLeft >= (editorLeft + editorRight) / 2
                && sendRight - sendLeft < screenWidth * .5;
    }
}
