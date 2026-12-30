package com.kern.app;

import android.content.Context;

/** Prompt-level tone presets. This changes the instructions, not model weights. */
public final class ReplyStyle {
    public static final String PREF = "reply_style";
    public static final String PREF_INSTRUCTION = "style_instruction";
    public static final String PREF_EXAMPLES = "style_examples";
    public static final String DEFAULT = "natural";

    public static final String[] IDS = {
            "natural", "cool", "blunt", "humor", "warm", "formal"
    };
    public static final String[] NAMES = {
            "自然平等", "克制少话", "直接有主见", "轻松幽默", "温柔有分寸", "正式简洁"
    };

    private ReplyStyle() {}

    public static String current(Context c) {
        String id = App.prefs(c).getString(PREF, DEFAULT);
        for (String known : IDS) {
            if (known.equals(id)) return id;
        }
        return DEFAULT;
    }

    public static String label(String id) {
        for (int i = 0; i < IDS.length; i++) {
            if (IDS[i].equals(id)) return NAMES[i];
        }
        return NAMES[0];
    }

    public static String instruction(String id) {
        if ("cool".equals(id)) {
            return "克制、少话、不主动升温；可以简短，不用每句都接，也不需要一直热情。";
        }
        if ("blunt".equals(id)) {
            return "直接、有主见、不绕弯；该拒绝就拒绝，该反问就反问，保持平等，不讨好。";
        }
        if ("humor".equals(id)) {
            return "轻松、幽默，可以轻微自嘲或嘴损，但别油腻、别强行营业。";
        }
        if ("warm".equals(id)) {
            return "温柔、有分寸，关心对方但不黏人、不卑微、不强行暧昧。";
        }
        if ("formal".equals(id)) {
            return "礼貌、简洁、专业，避免网络暧昧语气。";
        }
        return "保持平等、自然，有自己的节奏和判断；像普通朋友聊天，不刻意讨好、不卑微。";
    }
}
