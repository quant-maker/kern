package com.kern.app;

public final class SendControlCheck {
    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        check(SendControlPolicy.matches("发送", null, null), "Chinese send label");
        check(SendControlPolicy.matches("发送（1）", null, null), "Send count suffix");
        check(SendControlPolicy.matches("", "Send message", null), "Accessible description");
        check(SendControlPolicy.matches("", null, "com.tencent.mobileqq:id/btn_send"), "Explicit send ID");
        check(!SendControlPolicy.matches("发送给张三", null, null), "Forward contact should not match");
        check(!SendControlPolicy.matches("发送失败", null, null), "Status text should not match");
        check(!SendControlPolicy.matches("发送红包", null, null), "Payment action should not match");
        check(!SendControlPolicy.matches("", null, "app:id/send_red_packet"), "Unrelated ID should not match");
        check(SendControlPolicy.adjacent(10, 800, 280, 900, 300, 850, 370, 895, 400), "Multiline editor send button");
        check(!SendControlPolicy.adjacent(10, 800, 280, 900, 300, 100, 370, 145, 400), "Toolbar send should not match");
        check(!SendControlPolicy.adjacent(10, 800, 280, 900, 0, 800, 100, 900, 400), "Left-side action should not match");
        check(!SendControlPolicy.adjacent(10, 800, 280, 900, 150, 800, 400, 900, 400), "Large clickable container should not match");
        System.out.println("Send control regression passed: labels, IDs, descriptions and editor geometry");
    }
}
