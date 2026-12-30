package org.schabi.newpipe.views;

import android.content.Context;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Keep a usable seek track between the elapsed and total times, even in a small popup. */
public final class PlaybackTimeBar extends LinearLayout {
    private final Paint original = new Paint();
    private final int minTrack;
    private int defaultMinWidth;
    private TextView elapsed;
    private View seek;
    private TextView duration;

    public PlaybackTimeBar(final Context context, final AttributeSet attrs) {
        super(context, attrs);
        minTrack = Math.round(24 * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        // Both player and queue use this order, followed by optional live/rotation controls.
        elapsed = (TextView) getChildAt(0);
        seek = getChildAt(1);
        duration = (TextView) getChildAt(2);
        original.set(elapsed.getPaint());
        defaultMinWidth = Math.max(0, elapsed.getMinWidth());
    }

    @Override
    protected void onMeasure(final int widthSpec, final int heightSpec) {
        if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                && duration.getVisibility() == VISIBLE) {
            int space = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight()
                    - seek.getPaddingLeft() - seek.getPaddingRight() - minTrack;
            for (int i = 3; i < getChildCount(); i++) {
                final View button = getChildAt(i);
                if (button.getVisibility() != GONE) {
                    measureChildWithMargins(button, widthSpec, 0, heightSpec, 0);
                    final LayoutParams params = (LayoutParams) button.getLayoutParams();
                    space -= button.getMeasuredWidth() + params.leftMargin + params.rightMargin;
                }
            }
            fitTimes(Math.max(1, space / 2));
        } else {
            setTimes(defaultMinWidth, original.getTextSize());
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private void fitTimes(final int available) {
        // Always measure at the user's original size so enlarging a popup restores the text.
        final int desired = (int) Math.ceil(Math.max(textWidth(elapsed), textWidth(duration)));
        final int width = Math.min(available, Math.max(defaultMinWidth, desired));
        final float size = desired <= width ? original.getTextSize()
                : Math.max(1, (float) Math.floor(original.getTextSize() * (width - 1) / desired));
        setTimes(width, size);
    }

    private float textWidth(final TextView label) {
        final CharSequence text = label.getText();
        return original.measureText(text, 0, text.length());
    }

    private void setTimes(final int width, final float size) {
        // Leave the labels wrap_content. A new duration must remeasure the same window.
        if (elapsed.getMinWidth() != width) {
            elapsed.setMinWidth(width);
            duration.setMinWidth(width);
        }
        if (elapsed.getTextSize() != size) {
            elapsed.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            duration.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        }
    }
}
