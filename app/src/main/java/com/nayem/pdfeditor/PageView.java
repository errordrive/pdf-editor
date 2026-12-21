package com.nayem.pdfeditor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Renders one PDF page bitmap fit-width, with pinch zoom + pan,
 * tappable text-block highlights, and a live preview of queued edits
 * (cover rect + replacement text drawn in a matched Android typeface).
 */
public final class PageView extends View {

    public interface TapListener {
        /** Tap in PDF points (x from left, yFromTop from page top). */
        void onTap(float pdfX, float pdfYFromTop);
    }

    private Bitmap bitmap;
    private float pageW = 595f;   // points
    private float pageH = 842f;
    private List<PdfEngine.TextBlock> blocks = new ArrayList<>();
    private List<PdfEngine.Edit> edits = new ArrayList<>();
    private PdfEngine.TextBlock selected;
    private boolean showBlocks = true;
    private TapListener tapListener;

    private float zoom = 1f;
    private float panX = 0f;
    private float panY = 0f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GestureDetector gesture;
    private final ScaleGestureDetector scaler;
    private boolean scaling;

    public PageView(Context ctx) {
        super(ctx);
        setBackgroundColor(0xFF14181F);
        gesture = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (tapListener != null && bitmap != null) {
                    float[] p = viewToPdf(e.getX(), e.getY());
                    tapListener.onTap(p[0], p[1]);
                }
                return true;
            }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2,
                                              float dx, float dy) {
                if (scaling || zoom <= 1.01f) return false;
                panX -= dx;
                panY -= dy;
                clampPan();
                invalidate();
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (zoom > 1.01f) {
                    zoom = 1f; panX = 0f; panY = 0f;
                } else {
                    zoom = 2.2f;
                    // Keep the tapped point roughly centered.
                    float s = fitScale() * zoom;
                    float[] p = viewToPdf(e.getX(), e.getY());
                    panX = getWidth() / 2f - p[0] * s;
                    panY = getHeight() / 2f - p[1] * s;
                    clampPan();
                }
                invalidate();
                return true;
            }
        });
        scaler = new ScaleGestureDetector(ctx,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                        scaling = true;
                        return true;
                    }
                    @Override public boolean onScale(ScaleGestureDetector d) {
                        float old = zoom;
                        zoom = Math.max(1f, Math.min(4.5f, zoom * d.getScaleFactor()));
                        float ratio = zoom / old;
                        float fx = d.getFocusX();
                        float fy = d.getFocusY();
                        panX = fx - (fx - panX) * ratio;
                        panY = fy - (fy - panY) * ratio;
                        clampPan();
                        invalidate();
                        return true;
                    }
                    @Override public void onScaleEnd(ScaleGestureDetector d) {
                        scaling = false;
                    }
                });
    }

    public void setTapListener(TapListener l) { tapListener = l; }

    public void setPage(Bitmap bmp, float wPts, float hPts,
                        List<PdfEngine.TextBlock> pageBlocks,
                        List<PdfEngine.Edit> pageEdits) {
        bitmap = bmp;
        pageW = wPts;
        pageH = hPts;
        blocks = pageBlocks != null ? pageBlocks : new ArrayList<PdfEngine.TextBlock>();
        edits = pageEdits != null ? pageEdits : new ArrayList<PdfEngine.Edit>();
        selected = null;
        zoom = 1f; panX = 0f; panY = 0f;
        invalidate();
    }

    public void setEdits(List<PdfEngine.Edit> pageEdits) {
        edits = pageEdits != null ? pageEdits : new ArrayList<PdfEngine.Edit>();
        invalidate();
    }

    public void setSelected(PdfEngine.TextBlock b) {
        selected = b;
        invalidate();
    }

    public void setShowBlocks(boolean show) {
        showBlocks = show;
        invalidate();
    }

    public Bitmap bitmap() { return bitmap; }

    private float fitScale() {
        if (getWidth() == 0) return 1f;
        return getWidth() / pageW;
    }

    private float scale() { return fitScale() * zoom; }

    private void clampPan() {
        float s = scale();
        float contentW = pageW * s;
        float contentH = pageH * s;
        if (contentW <= getWidth()) panX = (getWidth() - contentW) / 2f;
        else panX = Math.max(getWidth() - contentW, Math.min(0f, panX));
        if (contentH <= getHeight()) panY = Math.max(0f, (getHeight() - contentH) / 2f);
        else panY = Math.max(getHeight() - contentH, Math.min(0f, panY));
    }

    /** view px -> PDF points, y measured from page top. */
    private float[] viewToPdf(float vx, float vy) {
        float s = scale();
        return new float[]{(vx - panX) / s, (vy - panY) / s};
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clampPan();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaler.onTouchEvent(event);
        gesture.onTouchEvent(event);
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) {
            paint.setColor(0xFF9AA3B2);
            paint.setTextSize(42f);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("Open a PDF or create the sample", getWidth() / 2f,
                    getHeight() / 2f, paint);
            paint.setTextAlign(Paint.Align.LEFT);
            return;
        }
        float s = scale();
        canvas.save();
        canvas.translate(panX, panY);
        canvas.scale(s, s);

        // Page shadow + bitmap (bitmap px -> points via dest rect)
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF000000);
        canvas.drawRect(2, 3, pageW + 2, pageH + 3, paint);
        RectF dest = new RectF(0, 0, pageW, pageH);
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(bitmap, null, dest, paint);

        // Queued edits preview: cover + new text
        for (PdfEngine.Edit e : edits) drawEditPreview(canvas, e);

        // Tappable block highlights
        if (showBlocks) {
            for (PdfEngine.TextBlock b : blocks) {
                if (isEdited(b)) continue;
                float top = b.topFromTop(pageH);
                boolean sel = b == selected;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(sel ? 0x33F43F5E : 0x1A2DD4BF);
                canvas.drawRect(b.x - 1, top, b.x + b.width + 1, top + b.height * 1.15f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth((sel ? 1.6f : 0.8f) / s * fitScale());
                paint.setColor(sel ? 0xFFF43F5E : 0x802DD4BF);
                canvas.drawRect(b.x - 1, top, b.x + b.width + 1, top + b.height * 1.15f, paint);
            }
        }
        canvas.restore();
    }

    private boolean isEdited(PdfEngine.TextBlock b) {
        for (PdfEngine.Edit e : edits) {
            if (e.type != PdfEngine.Edit.ADD
                    && Math.abs(e.x - b.x) < 1f
                    && Math.abs(e.baselineY - b.baselineY) < 1f) return true;
        }
        return false;
    }

    private void drawEditPreview(Canvas canvas, PdfEngine.Edit e) {
        float baselineFromTop = pageH - e.baselineY;
        if (e.type == PdfEngine.Edit.REPLACE || e.type == PdfEngine.Edit.DELETE) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(e.bgColor);
            float top = baselineFromTop - e.fontSize * 1.04f;
            canvas.drawRect(e.x - 1.5f, top, e.x + e.width + 1.5f,
                    baselineFromTop + e.fontSize * 0.28f, paint);
            if (e.type == PdfEngine.Edit.DELETE) return;
        }
        if (e.newText == null || e.newText.isEmpty()) return;
        textPaint.setColor(e.textColor);
        textPaint.setTextSize(e.fontSize);
        textPaint.setTypeface(androidTypeface(e.kind, e.bold, e.italic));
        textPaint.setTextScaleX(1f);
        if (e.fitWidth && e.type == PdfEngine.Edit.REPLACE && e.width > 0) {
            float natural = textPaint.measureText(e.newText);
            if (natural > 0) {
                float sx = e.width / natural;
                textPaint.setTextScaleX(Math.max(0.45f, Math.min(1.8f, sx)));
            }
        }
        canvas.drawText(e.newText, e.x, baselineFromTop, textPaint);
        textPaint.setTextScaleX(1f);
    }

    static Typeface androidTypeface(int kind, boolean bold, boolean italic) {
        Typeface base;
        switch (kind) {
            case PdfEngine.KIND_SERIF: base = Typeface.SERIF; break;
            case PdfEngine.KIND_MONO: base = Typeface.MONOSPACE; break;
            default: base = Typeface.SANS_SERIF; break;
        }
        int style = Typeface.NORMAL;
        if (bold && italic) style = Typeface.BOLD_ITALIC;
        else if (bold) style = Typeface.BOLD;
        else if (italic) style = Typeface.ITALIC;
        return Typeface.create(base, style);
    }
}
