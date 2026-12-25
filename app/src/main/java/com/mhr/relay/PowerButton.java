package com.mhr.relay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Round power button: grey when off, spinning amber while starting, green when ready. */
public class PowerButton extends View {
    static final int OFF = 0, STARTING = 1, ON = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private int state = OFF;

    public PowerButton(Context context) {
        super(context);
        setClickable(true);
        setFocusable(true);
        setContentDescription("روشن و خاموش");
    }

    void setState(int value) {
        if (state == value) return;
        state = value;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(cx, cy);
        int color = state == ON ? 0xFF5FD39A : state == STARTING ? 0xFFF2A541 : 0xFF6E869C;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor((color & 0x00FFFFFF) | 0x22000000);
        canvas.drawCircle(cx, cy, r, paint);
        paint.setColor(isPressed() ? 0xFF22405C : 0xFF182F46);
        canvas.drawCircle(cx, cy, r * 0.78f, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(color);
        paint.setStrokeWidth(r * 0.035f);
        box.set(cx - r * 0.78f, cy - r * 0.78f, cx + r * 0.78f, cy + r * 0.78f);
        if (state == STARTING) {
            float angle = (System.currentTimeMillis() % 1200) * 0.3f;
            canvas.drawArc(box, angle, 100, false, paint);
            postInvalidateOnAnimation();
        } else {
            canvas.drawOval(box, paint);
        }

        paint.setStrokeWidth(r * 0.08f);
        box.set(cx - r * 0.27f, cy - r * 0.23f, cx + r * 0.27f, cy + r * 0.31f);
        canvas.drawArc(box, -55, 290, false, paint);
        canvas.drawLine(cx, cy - r * 0.34f, cx, cy, paint);
    }

    /** Acts the moment the finger touches the button, not when it lifts. */
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            setPressed(true);
            performClick();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            setPressed(false);
        }
        return true;
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }
}
