package com.qingyu.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Hand-drawn key area. Drawing 40 keys is cheaper than inflating 40 Buttons. */
public class KeyboardView extends View {
    public interface Listener {
        void onKey(String code);
    }

    public static final int LAYOUT_QWERTY = 0;
    public static final int LAYOUT_SYMBOLS = 1;
    public static final int LAYOUT_NUMBERS = 2;

    private static final String[][] ROWS_QWERTY = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"SHIFT", "z", "x", "c", "v", "b", "n", "m", "DEL"},
            {"SYM", "NUM", "LANG", "SPACE", "COMMA", "PERIOD", "ENTER"}
    };
    private static final String[][] ROWS_SYMBOLS = {
            {"，", "。", "？", "！", "、", "；", "：", "（", "）"},
            {"“", "”", "‘", "’", "【", "】", "《", "》", "…"},
            {"～", "@", "#", "¥", "%", "&", "*", "-", "+"},
            {"BACK", "SPACE", "DEL"}
    };
    private static final String[][] ROWS_NUMBERS = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"-", "/", ":", ";", "(", ")", "¥", "&", "@", "."},
            {"BACK", "SPACE", "DEL"}
    };

    private static final class Key {
        String code;
        String label;
        float l, t, r, b;
        boolean accent;
    }

    private final List<Key> keys = new ArrayList<>();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float density;
    private float rowH;
    private float gap;
    private float padX;
    private float padY;
    private int layout = LAYOUT_QWERTY;
    private boolean shift = false;
    private String langLabel = "中";
    private Key pressed;
    private Listener listener;

    public KeyboardView(Context context) {
        super(context);
        init();
    }

    public KeyboardView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        rowH = 51 * density;
        gap = 5 * density;
        padX = 4 * density;
        padY = 5 * density;
        fillPaint.setColor(Color.parseColor("#FFFFFF"));
        pressPaint.setColor(Color.parseColor("#D9DCF5"));
        accentPaint.setColor(Color.parseColor("#5B5BD6"));
        textPaint.setColor(Color.parseColor("#1D2230"));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(false);
        setBackgroundColor(Color.parseColor("#F6F7FB"));
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public int getKeyboardLayout() {
        return layout;
    }

    public void setState(int layout, boolean shift, String langLabel) {
        boolean changed = this.layout != layout || this.shift != shift
                || (langLabel != null && !langLabel.equals(this.langLabel));
        this.layout = layout;
        this.shift = shift;
        if (langLabel != null) this.langLabel = langLabel;
        if (changed) {
            rebuild();
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int rows = rows().length;
        int h = Math.round(padY * 2 + rows * rowH + (rows - 1) * gap);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuild();
    }

    private String[][] rows() {
        if (layout == LAYOUT_SYMBOLS) return ROWS_SYMBOLS;
        if (layout == LAYOUT_NUMBERS) return ROWS_NUMBERS;
        return ROWS_QWERTY;
    }

    private void rebuild() {
        keys.clear();
        int width = getWidth();
        if (width <= 0) return;
        String[][] rows = rows();
        float left0 = padX;
        float right0 = width - padX;
        float y = padY;
        for (String[] row : rows) {
            float totalWeight = 0;
            for (String code : row) totalWeight += weightOf(code);
            float usable = (right0 - left0) - gap * (row.length - 1);
            float x = left0;
            for (String code : row) {
                Key k = new Key();
                k.code = code;
                k.label = labelOf(code);
                k.accent = accentOf(code);
                float w = usable * weightOf(code) / totalWeight;
                k.l = x;
                k.r = x + w;
                k.t = y;
                k.b = y + rowH;
                x += w + gap;
                keys.add(k);
            }
            y += rowH + gap;
        }
    }

    private float weightOf(String code) {
        if ("SPACE".equals(code)) return 4.0f;
        if ("ENTER".equals(code)) return 1.55f;
        if ("SHIFT".equals(code)) return 1.25f;
        if ("DEL".equals(code)) return 1.15f;
        if ("BACK".equals(code)) return 1.2f;
        if ("SYM".equals(code) || "NUM".equals(code) || "LANG".equals(code)) return 1.05f;
        return 1.0f;
    }

    private boolean accentOf(String code) {
        return "ENTER".equals(code) || ("SHIFT".equals(code) && shift);
    }

    private String labelOf(String code) {
        if (code.startsWith("sym:")) return code.substring(4);
        switch (code) {
            case "SHIFT": return "⇧";
            case "DEL": return "⌫";
            case "SPACE": return "空格";
            case "ENTER": return "发送";
            case "SYM": return "符";
            case "NUM": return "123";
            case "LANG": return langLabel;
            case "COMMA": return cnModeSymbol("，", ",");
            case "PERIOD": return cnModeSymbol("。", ".");
            case "BACK": return "返回";
            default:
                if (code.length() == 1 && shift && Character.isLetter(code.charAt(0))) {
                    return code.toUpperCase();
                }
                return code;
        }
    }

    private String cnModeSymbol(String cn, String en) {
        return "中".equals(langLabel) ? cn : en;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float radius = 9 * density;
        for (Key k : keys) {
            Paint p;
            boolean whiteText;
            if (k.accent) {
                p = accentPaint;
                whiteText = true;
            } else if (k == pressed) {
                p = pressPaint;
                whiteText = false;
            } else {
                p = fillPaint;
                whiteText = false;
            }
            canvas.drawRoundRect(k.l, k.t, k.r, k.b, radius, radius, p);
            textPaint.setColor(whiteText ? Color.WHITE : Color.parseColor("#1D2230"));
            float size = k.label.length() > 1 ? 14.5f * density : 21f * density;
            if ("LANG".equals(k.code)) size = 17f * density;
            if ("SPACE".equals(k.code)) size = 14.5f * density;
            textPaint.setTextSize(size);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = (k.t + k.b) / 2 - (fm.ascent + fm.descent) / 2;
            canvas.drawText(k.label, (k.l + k.r) / 2, baseline, textPaint);
        }
    }

    private Key hit(float x, float y) {
        for (Key k : keys) {
            if (x >= k.l && x <= k.r && y >= k.t && y <= k.b) return k;
        }
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            Key k = hit(event.getX(), event.getY());
            if (k == null) return false;
            pressed = k;
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            invalidate();
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (pressed != null) {
                Key k = hit(event.getX(), event.getY());
                if (k != pressed) {
                    pressed = k;
                    invalidate();
                }
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP) {
            Key up = hit(event.getX(), event.getY());
            Key was = pressed;
            pressed = null;
            invalidate();
            if (was != null && was == up && listener != null) {
                performClick();
                listener.onKey(was.code);
            }
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            pressed = null;
            invalidate();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
