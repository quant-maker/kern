package com.kern.app;

/** Editor observations are independent of how text arrived: keys, paste or replacement. */
public final class ReplyDraftTracker {
    private String scope = "";
    private String draft = "";
    private String context;

    public void reset(String scope) {
        this.scope = scope == null ? "" : scope;
        draft = "";
        context = null;
    }

    public String context() { return context; }
    public String draft() { return draft; }

    public void beforeInput(String context) {
        if (this.context == null) this.context = context;
    }

    public void remember(String scope, String text, String beforeContext) {
        if (!this.scope.equals(scope)) reset(scope);
        if (text == null) return;
        draft = text.trim();
        if (draft.isEmpty()) context = null;
        else if (context == null) context = beforeContext;
    }

    /** Returns only the final observed draft when that same editor becomes empty. */
    public String observe(String scope, String text, String beforeContext, boolean composing, boolean deleting) {
        if (!this.scope.equals(scope)) { reset(scope); return null; }
        if (text == null) return null; // Disconnected InputConnection is not a send.
        String now = text.trim();
        if (!now.isEmpty()) {
            draft = now;
            if (context == null && !composing) context = beforeContext;
            return null;
        }
        String finalText = draft;
        draft = "";
        if (finalText.isEmpty() || composing || deleting) { context = null; return null; }
        return finalText;
    }

    public void finish() { draft = ""; context = null; }
}
