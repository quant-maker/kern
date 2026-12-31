package com.kern.app;

public final class ReplyDraftCheck {
    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        ReplyDraftTracker tracker = new ReplyDraftTracker();
        tracker.reset("alice");
        tracker.beforeInput("Alice question");
        tracker.remember("alice", "手动输入", "changed context");
        tracker.remember("alice", "最终改写的回复", "changed context");
        check("最终改写的回复".equals(tracker.observe("alice", "", "", false, false)), "Final edit missing");
        check("Alice question".equals(tracker.context()), "Context was captured after sending");
        tracker.finish();
        // Paste is an editor observation, not a key event.
        check(tracker.observe("alice", "整段粘贴的消息", "paste question", false, false) == null, "Paste learned before sending");
        check(tracker.observe("alice", null, "", false, false) == null, "Disconnected editor learned as send");
        check("整段粘贴的消息".equals(tracker.observe("alice", "", "", false, false)), "Pasted reply not learned");
        tracker.finish();
        tracker.remember("alice", "删除这段草稿", "question");
        check(tracker.observe("alice", "", "", false, true) == null, "Deletion learned");
        tracker.remember("alice", "nihao", "question");
        check(tracker.observe("alice", "", "", true, false) == null, "Raw pinyin learned");
        tracker.remember("alice", "Alice 私密草稿", "Alice context");
        check(tracker.observe("bob", "", "Bob context", false, false) == null, "Scope switch learned old draft");
        check(tracker.context() == null && tracker.draft().isEmpty(), "Scope switch retained draft/context");
        tracker.remember("bob", "未发送的推荐", "Bob question");
        check(tracker.observe("bob", "未发送的推荐", "", false, false) == null, "Unsent suggestion learned");
        check("未发送的推荐".equals(tracker.observe("bob", "", "", false, false)), "Sent suggestion missing");
        check(tracker.observe("bob", "", "", false, false) == null, "Same clear learned twice");
        System.out.println("Draft regression passed: typing, edits, paste, deletion, disconnect and scope changes");
    }
}
