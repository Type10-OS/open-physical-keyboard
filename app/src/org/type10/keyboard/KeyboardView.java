// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The keyboard of the phone. Its first child is the hint, the others are the keys: those that are
 * beside the keyboard at the right of the hint, the rest in rows.
 */
public class KeyboardView extends ViewGroup {
    /** What a key shows. The functions have a place each, null if not set. */
    record State(Face face, boolean set, List<Drawable> functions, CharSequence spoken) {}

    private static final int KEY_HEIGHT = 48, GAP = 4, ICON = 19;
    /** Width of a key beside the keyboard, in keys. */
    private static final float ABOVE = 2.5f;

    private final float mDensity = getResources().getDisplayMetrics().density;
    private Rows mRows;

    public KeyboardView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    void setRows(Rows rows, Consumer<String> clicked) {
        if (rows.equals(mRows)) {
            return;
        }
        mRows = rows;
        removeViews(1, getChildCount() - 1);
        for (String name : rows.above()) {
            addView(new KeyView(getContext(), name, clicked));
        }
        for (List<Rows.Key> row : rows.rows()) {
            for (Rows.Key key : row) {
                addView(key.name() != null ? new KeyView(getContext(), key.name(), clicked)
                        : new KeyView(getContext(), Face.icon(getContext(), key.scanCode() == 14
                                ? R.drawable.ic_key_backspace : R.drawable.ic_key_enter)));
            }
        }
    }

    void setStates(Map<String, State> states) {
        for (int i = 1; i < getChildCount(); i++) {
            KeyView key = (KeyView) getChildAt(i);
            if (key.mName != null) {
                key.setState(states.get(key.mName));
            }
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        float unit = unit(width);
        View hint = getChildAt(0);
        int inner = width - getPaddingLeft() - getPaddingRight();
        int above = mRows == null ? 0 : mRows.above().size();
        hint.measure(MeasureSpec.makeMeasureSpec(Math.round(inner - above * ABOVE * unit
                - px(GAP)), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED);
        setMeasuredDimension(width, getPaddingTop() + top()
                + (mRows == null ? 0 : mRows.rows().size()) * px(KEY_HEIGHT) + getPaddingBottom());
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        View hint = getChildAt(0);
        int height = top() - px(GAP);
        int y = getPaddingTop();
        int offset = y + (height - hint.getMeasuredHeight()) / 2;
        hint.layout(getPaddingLeft(), offset, getPaddingLeft() + hint.getMeasuredWidth(),
                offset + hint.getMeasuredHeight());
        if (mRows == null) {
            return;
        }
        float unit = unit(right - left);
        int child = 1;
        float x = right - left - getPaddingRight() - mRows.above().size() * ABOVE * unit;
        for (int i = 0; i < mRows.above().size(); i++, x += ABOVE * unit) {
            place(getChildAt(child++), x, y, ABOVE * unit, px(KEY_HEIGHT));
        }
        y += top();
        for (List<Rows.Key> row : mRows.rows()) {
            x = getPaddingLeft();
            for (Rows.Key key : row) {
                place(getChildAt(child++), x, y, key.width() * unit, px(KEY_HEIGHT));
                x += key.width() * unit;
            }
            y += px(KEY_HEIGHT);
        }
    }

    /** The gap belongs to the key, so that no touch falls between two. */
    private static void place(View key, float x, float y, float width, int height) {
        int left = Math.round(x);
        int top = Math.round(y);
        int right = Math.round(x + width);
        key.measure(MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        key.layout(left, top, right, top + height);
    }

    private int top() {
        return Math.max(getChildAt(0).getMeasuredHeight(), px(KEY_HEIGHT)) + px(GAP);
    }

    private float unit(int width) {
        float keys = 1;
        for (List<Rows.Key> row : mRows == null ? List.<List<Rows.Key>>of() : mRows.rows()) {
            float sum = 0;
            for (Rows.Key key : row) {
                sum += key.width();
            }
            keys = Math.max(keys, sum);
        }
        return (width - getPaddingLeft() - getPaddingRight()) / keys;
    }

    private int px(int dp) {
        return Math.round(dp * mDensity);
    }

    /** One key. A key without a name cannot be changed. */
    private final class KeyView extends View {
        final String mName;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mPlace = new RectF();
        private State mState;

        KeyView(Context context, Face face) {
            super(context);
            mName = null;
            mState = new State(face, false, List.of(), null);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        KeyView(Context context, String name, Consumer<String> clicked) {
            super(context);
            mName = name;
            setFocusable(true);
            setOnClickListener(view -> clicked.accept(name));
            TypedValue value = new TypedValue();
            context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value,
                    true);
            setForeground(context.getDrawable(value.resourceId));
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int gap = px(GAP) / 2;
                    outline.setRoundRect(gap, gap, view.getWidth() - gap, view.getHeight() - gap,
                            px(9));
                }
            });
        }

        void setState(State state) {
            mState = state;
            setContentDescription(state.spoken);
            invalidate();
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(Button.class.getName());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mState == null) {
                return;
            }
            float gap = px(GAP) / 2f;
            mPlace.set(gap, gap, getWidth() - gap, getHeight() - gap);
            if (mName == null) {
                mPlace.inset(mDensity / 2, mDensity / 2);
                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setStrokeWidth(mDensity);
                mPaint.setColor(getContext().getColor(com.android.settingslib.widget.theme.R.color
                        .settingslib_materialColorOutlineVariant));
            } else {
                mPaint.setColor(getContext().getColor(mState.set ? R.color.key_set
                        : com.android.settingslib.widget.theme.R.color
                                .settingslib_materialColorSurfaceContainerHighest));
            }
            canvas.drawRoundRect(mPlace, px(9), px(9), mPaint);
            int ink = getContext().getColor(mState.set ? R.color.key_set_text
                    : mName == null ? com.android.settingslib.widget.theme.R.color
                            .settingslib_materialColorOnSurfaceVariant
                    : com.android.settingslib.widget.theme.R.color
                            .settingslib_materialColorOnSurface);
            mPlace.inset(px(3), 0);
            List<Drawable> functions = mState.functions;
            boolean icons = functions.stream().anyMatch(icon -> icon != null);
            if (icons) {
                drawFunctions(canvas, functions);
                mPlace.bottom = mPlace.centerY();
            }
            boolean letter = mName != null && Phone.isLetter(mName);
            mState.face.draw(canvas, mPlace, px(icons || !letter ? 15 : 18), ink);
        }

        /** Two places for the presses of a letter, so that left is short and right is long. */
        private void drawFunctions(Canvas canvas, List<Drawable> functions) {
            List<Drawable> icons = new ArrayList<>(functions);
            if (!Phone.isLetter(mName)) {
                icons.removeIf(icon -> icon == null);
            }
            float step = Math.min(px(ICON + 3), mPlace.width() / icons.size());
            int size = Math.round(Math.min(px(ICON), step));
            float x = mPlace.centerX() - step * icons.size() / 2 + (step - size) / 2;
            int y = Math.round(mPlace.bottom - size - px(3));
            for (Drawable icon : icons) {
                if (icon != null) {
                    icon.setBounds(Math.round(x), y, Math.round(x) + size, y + size);
                    icon.draw(canvas);
                }
                x += step;
            }
        }
    }
}
