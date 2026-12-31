package com.kern.app;

import android.content.Context;
import java.util.*;

/** Exercises shipping scope/storage logic against an in-memory preferences adapter. */
public final class ConversationCheck {
    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Context context = new Context();
        ChatStore store = new ChatStore();
        String app = "com.tencent.mm";
        // Legacy per-app histories must never enter a new scoped conversation.
        List<ChatStore.Msg> legacy = ConversationContext.parseText("对方：旧账号私人内容");
        store.saveSnapshot(app, legacy);
        ClipboardContext.merge(context, app, legacy);
        ConversationContext.Session alice = ConversationContext.begin(context, app);
        check(ConversationContext.messages(context, store, alice).isEmpty(), "Leaked legacy app history");
        alice = ConversationContext.observeTitle(context, alice.key, "Alice");
        store.saveSnapshot(alice.key, ConversationContext.parseText("对方：Alice 的消息"));
        ConversationContext.Session bob = ConversationContext.observeTitle(context, alice.key, "Bob");
        check(!alice.key.equals(bob.key), "Title switch did not rotate scope");
        check(ConversationContext.messages(context, store, bob).isEmpty(), "Alice context leaked into Bob");
        check(ConversationContext.observeTitle(context, alice.key, "Old stale callback") == null, "Stale scope accepted");
        List<ChatStore.Msg> edited = ConversationContext.parseText("对方：Bob 的问题\n我：自己手输\n  下一行");
        ConversationContext.replace(context, bob, edited);
        store.saveSnapshot(bob.key, legacy);
        check(ConversationContext.messages(context, store, bob).get(0).text.equals("Bob 的问题"), "Capture overwrote manual edit");
        check(ConversationContext.messages(context, store, bob).get(1).mine, "Speaker lost");
        check(ConversationContext.messages(context, store, bob).get(1).text.equals("自己手输\n下一行"), "Multiline lost");
        check(ConversationContext.format(ConversationContext.parseText(ConversationContext.format(edited)))
                .equals(ConversationContext.format(edited)), "Edit round trip");
        ConversationContext.appendMine(context, store, bob, "粘贴后发送的最终回复");
        List<ChatStore.Msg> finalMessages = ConversationContext.messages(context, store, bob);
        check(finalMessages.get(finalMessages.size()-1).text.equals("粘贴后发送的最终回复"), "Final pasted reply missing");
        ConversationContext.savePrompt(context, bob, "Bob actual request");
        check(ConversationContext.lastPrompt(context, alice).isEmpty(), "Prompt leaked across scope");
        check(ConversationContext.lastPrompt(context, bob).equals("Bob actual request"), "Prompt not stored");
        ConversationContext.Session nextOpen = ConversationContext.begin(context, app);
        nextOpen = ConversationContext.observeTitle(context, nextOpen.key, "Bob");
        check(!bob.key.equals(nextOpen.key), "Same display name automatically restored old scope");
        check(ConversationContext.messages(context, store, nextOpen).isEmpty(), "Reentry reused history");
        ConversationContext.selectOnReturn(context, bob);
        check(ConversationContext.begin(context, app).key.equals(bob.key), "Explicit resume failed");
        ConversationContext.selectOnReturn(context, bob);
        ConversationContext.Session otherApp = ConversationContext.begin(context, "com.tencent.mobileqq");
        check(!bob.key.equals(otherApp.key), "Explicit resume crossed apps");
        ConversationContext.replace(context, bob, Collections.emptyList());
        check(ConversationContext.messages(context, store, bob).isEmpty(), "Clear fell back to stale capture");
        ConversationContext.useCapture(context, store, bob);
        check(!ConversationContext.edited(context, bob), "Capture mode not restored");
        check(ConversationContext.messages(context, store, bob).isEmpty(), "Capture restore reused stale content");
        check(ConversationContext.saved(context, app).size() == 3, "Saved session list missing");
        System.out.println("Conversation regression passed: isolation, legacy exclusion, editing, paste, resume and clear");
    }
}
