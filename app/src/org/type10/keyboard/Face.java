// SPDX-License-Identifier: MIT

package org.type10.keyboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/** What stands on a key: a letter, a short text or a picture. */
final class Face {
    private final String mText;
    private final Drawable mIcon;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Face(String text, Drawable icon) {
        mText = text;
        mIcon = icon;
        mPaint.setTextAlign(Paint.Align.CENTER);
        mPaint.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
    }

    static Face of(Context context, String key) {
        Names.Name name = Names.find(Names.KEYS, key);
        if (name == null) {
            return new Face(key, null);
        }
        // Alt, Sym and Fn have the same names as keys and as functions.
        return name.icon() != 0 ? icon(context, name.icon())
                : new Face(Names.worksAs(context, key), null);
    }

    /** The function that the key has instead of its own. */
    static Face ofFunction(Context context, String key, String as) {
        Names.Name name = Names.find(Names.WORKS_AS, as);
        return switch (as) {
            case "shortcut" -> new Face(context.getString(R.string.short_shortcut,
                    Names.worksAs(context, key.startsWith("shift") ? "shift" : key)), null);
            case "ptt" -> new Face(context.getString(R.string.short_ptt), null);
            default -> name != null && name.icon() != 0 ? icon(context, name.icon())
                    : new Face(Names.worksAs(context, as), null);
        };
    }

    static Face icon(Context context, int icon) {
        return new Face(null, context.getDrawable(icon).mutate());
    }

    static Face text(String text) {
        return new Face(text, null);
    }

    /** Draws in the middle of a place, smaller if the text would not fit. */
    void draw(Canvas canvas, RectF place, float textSize, int color) {
        if (mIcon != null) {
            int half = Math.round(textSize * 0.6f);
            int x = Math.round(place.centerX());
            int y = Math.round(place.centerY());
            mIcon.setBounds(x - half, y - half, x + half, y + half);
            mIcon.setTint(color);
            mIcon.draw(canvas);
            return;
        }
        mPaint.setColor(color);
        mPaint.setTextSize(textSize);
        float width = mPaint.measureText(mText);
        if (width > place.width()) {
            mPaint.setTextSize(textSize * place.width() / width);
        }
        canvas.drawText(mText, place.centerX(),
                place.centerY() - (mPaint.ascent() + mPaint.descent()) / 2, mPaint);
    }

    /** The key alone, as it stands before a line and above its sheet. */
    static final class Cap extends Drawable {
        private final Face mFace;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mPlace = new RectF();
        private final int mSize;
        private final int mColor;

        Cap(Context context, Face face) {
            mFace = face;
            mSize = Math.round(32 * context.getResources().getDisplayMetrics().density);
            mPaint.setColor(context.getColor(R.color.key_set));
            mColor = context.getColor(R.color.key_set_text);
        }

        @Override
        public void draw(Canvas canvas) {
            mPlace.set(getBounds());
            canvas.drawRoundRect(mPlace, mPlace.height() / 4, mPlace.height() / 4, mPaint);
            mPlace.inset(mPlace.width() / 10, 0);
            mFace.draw(canvas, mPlace, mPlace.height() * 0.5f, mColor);
        }

        @Override
        public int getIntrinsicWidth() {
            return mSize;
        }

        @Override
        public int getIntrinsicHeight() {
            return mSize;
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter filter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
