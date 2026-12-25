package io.github.azip52.nativefloating;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** One continuous shadow around the task and the outside of both visible resize arcs. */
final class FloatingShadow extends View {
    static final float ARC_RADIUS_DP = FreeformControls.CORNER_RADIUS_DP + 2f;
    static final float ARC_STROKE_DP = 2.6f;
    private final Path outline = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    final int padding;

    FloatingShadow(Context context, float density) {
        super(context);
        this.density = density;
        padding = Math.round(16 * density);
        paint.setColor(Color.BLACK);
        paint.setShadowLayer(6 * density, 0, 2 * density, Color.BLACK);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float left = padding;
        float top = padding;
        float right = width - padding;
        float bottom = height - padding;
        float r = Math.min(FreeformControls.CORNER_RADIUS_DP * density,
                Math.min(right - left, bottom - top) / 2f);
        outline.rewind();
        if (r <= 0) {
            return;
        }
        float outer = (ARC_RADIUS_DP + ARC_STROKE_DP / 2f) * density;
        float extra = outer - r;
        // Taper the straight sides into the protruding arcs, keeping their painted ends inside.
        outline.moveTo(left + r, top);
        outline.lineTo(right - r, top);
        outline.arcTo(right - 2 * r, top, right, top + 2 * r, 270, 90, false);
        outline.lineTo(right, bottom - r - extra);
        outline.quadTo(right + extra, bottom - r - extra, right + extra, bottom - r);
        outline.arcTo(right - r - outer, bottom - r - outer, right + extra, bottom + extra, 0, 90, false);
        outline.quadTo(right - r - extra, bottom + extra, right - r - extra, bottom);
        outline.lineTo(left + r + extra, bottom);
        outline.quadTo(left + r + extra, bottom + extra, left + r, bottom + extra);
        outline.arcTo(left - extra, bottom - r - outer, left + r + outer, bottom + extra, 90, 90, false);
        outline.quadTo(left - extra, bottom - r - extra, left, bottom - r - extra);
        outline.lineTo(left, top + r);
        outline.arcTo(left, top, left + 2 * r, top + 2 * r, 180, 90, false);
        outline.close();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int save = canvas.save();
        canvas.clipOutPath(outline);
        canvas.drawPath(outline, paint);
        canvas.restoreToCount(save);
    }
}
