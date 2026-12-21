package com.nayem.pdfeditor;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.OverScroller;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * iOS-style editor canvas: page floats with soft shadow + rounded
 * corners on a grouped-background backdrop. Pinch zoom/pan transform
 * the cached bitmap (no re-render during gestures), fling inertia,
 * rubber-band edges, animated double-tap zoom, page swipe at fit zoom.
 *
 * WYSIWYG preview: the bitmap always comes from the real edited PDF
 * (Rust apply -> PdfRenderer), so edited text is never drawn over the
 * original glyphs. This view only draws outlines/chips — never text.
 */
public final class PageView extends View {

    public interface TapListener {
        /** Tap in PDF points (x from left, yFromTop from page top). */
        void onTap(float pdfX, float pdfYFromTop);
    }

    public interface PageSwipeListener {
        /** dir: +1 next page, -1 previous page (fit-zoom horizontal fling). */
        void onPageSwipe(int dir);
    }

    private Bitmap bitmap;
    private float pageW = 595f;   // points
    private float pageH = 842f;
    private List<PdfEngine.TextBlock> blocks = new ArrayList<>();
    private List<PdfEngine.Edit> edits = new ArrayList<>();
    private PdfEngine.TextBlock selected;
    private boolean showBlocks = true;
    private TapListener tapListener;
    private PageSwipeListener swipeListener;
    private boolean darkTheme = true;
    // Crossfade state for WYSIWYG preview swaps (no flicker/jump).
    private Bitmap fadeFromBitmap;
    private float fadeAlpha = 1f;
    private ValueAnimator fadeAnimator;
    private float selectionPulse = 1f;

    private float zoom = 1f;
    private float panX = 0f;
    private float panY = 0f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF destRect = new RectF();
    private final RectF tmpRect = new RectF();
    private final Path clipPath = new Path();
    private OverScroller scroller;
    private ValueAnimator zoomAnimator;
    private final GestureDetector gesture;
    private final ScaleGestureDetector scaler;
    private boolean scaling;

    public PageView(Context ctx) {
        super(ctx);
        setBackgroundColor(0xFF1C1C1E);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        scroller = new OverScroller(ctx);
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
                rubberBand();
                invalidate();
                return true;
            }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2,
                                             float velocityX, float velocityY) {
                if (zoom <= 1.01f) {
                    // iOS-style page swipe with velocity at fit zoom.
                    if (swipeListener != null
                            && Math.abs(velocityX) > 700
                            && Math.abs(velocityX) > Math.abs(velocityY) * 1.6f) {
                        swipeListener.onPageSwipe(velocityX < 0 ? 1 : -1);
                        return true;
                    }
                    return false;
                }
                float s = scale();
                int minX = (int) Math.min(0, getWidth() - pageW * s);
                int minY = (int) Math.min(0, getHeight() - pageH * s);
                scroller.fling((int) panX, (int) panY,
                        (int) velocityX, (int) velocityY,
                        minX, 0, minY, 0);
                postInvalidateOnAnimation();
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                float targetZoom = zoom > 1.01f ? 1f : 2.2f;
                float[] p = viewToPdf(e.getX(), e.getY());
                float targetPanX, targetPanY;
                if (targetZoom == 1f) {
                    targetPanX = 0f; targetPanY = 0f;
                } else {
                    float s = fitScale() * targetZoom;
                    targetPanX = getWidth() / 2f - p[0] * s;
                    targetPanY = getHeight() / 2f - p[1] * s;
                }
                animateZoom(targetZoom, targetPanX, targetPanY);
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
    public void setPageSwipeListener(PageSwipeListener l) { swipeListener = l; }

    public void setDarkTheme(boolean dark) {
        darkTheme = dark;
        setBackgroundColor(dark ? 0xFF1C1C1E : 0xFFF2F2F7);
        invalidate();
    }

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
        if (b != null) {
            // Springy selection scale-in (iOS feel).
            selectionPulse = 0.92f;
            ValueAnimator pulse = ValueAnimator.ofFloat(0.92f, 1f);
            pulse.setDuration(260);
            pulse.setInterpolator(new OvershootInterpolator(1.4f));
            pulse.addUpdateListener(a -> {
                selectionPulse = (float) a.getAnimatedValue();
                invalidate();
            });
            pulse.start();
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        }
        invalidate();
    }

    /**
     * Swap in a freshly rendered page bitmap (WYSIWYG preview after an
     * edit) keeping zoom/pan exactly where they were, crossfading over
     * ~120ms so there is no jump or flicker.
     */
    public void swapBitmap(Bitmap bmp, List<PdfEngine.Edit> pageEdits) {
        if (bmp == null) return;
        fadeFromBitmap = bitmap;
        bitmap = bmp;
        edits = pageEdits != null ? pageEdits : new ArrayList<PdfEngine.Edit>();
        if (fadeAnimator != null) fadeAnimator.cancel();
        fadeAlpha = 0f;
        fadeAnimator = ValueAnimator.ofFloat(0f, 1f);
        fadeAnimator.setDuration(120);
        fadeAnimator.setInterpolator(new DecelerateInterpolator());
        fadeAnimator.addUpdateListener(a -> {
            fadeAlpha = (float) a.getAnimatedValue();
            if (fadeAlpha >= 1f) fadeFromBitmap = null;
            invalidate();
        });
        fadeAnimator.start();
        invalidate();
    }

    public void setShowBlocks(boolean show) {
        showBlocks = show;
        invalidate();
    }

    public Bitmap bitmap() { return bitmap; }

    public void zoomFit() {
        animateZoom(1f, 0f, 0f);
    }

    private void animateZoom(float targetZoom, float targetPanX, float targetPanY) {
        if (zoomAnimator != null) zoomAnimator.cancel();
        final float startZoom = zoom, startX = panX, startY = panY;
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f);
        zoomAnimator.setDuration(240);
        zoomAnimator.setInterpolator(new DecelerateInterpolator());
        zoomAnimator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            zoom = startZoom + (targetZoom - startZoom) * t;
            panX = startX + (targetPanX - startX) * t;
            panY = startY + (targetPanY - startY) * t;
            clampPan();
            invalidate();
        });
        zoomAnimator.start();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            panX = scroller.getCurrX();
            panY = scroller.getCurrY();
            clampPan();
            postInvalidateOnAnimation();
        }
    }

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

    /** Damped overscroll past edges; springs back on finger up. */
    private void rubberBand() {
        float s = scale();
        float contentW = pageW * s;
        float contentH = pageH * s;
        float maxOver = 90f * getResources().getDisplayMetrics().density;
        if (contentW <= getWidth()) {
            panX = (getWidth() - contentW) / 2f;
        } else {
            float min = getWidth() - contentW;
            if (panX > 0) panX = Math.min(maxOver, panX * 0.45f);
            else if (panX < min) panX = min - Math.min(maxOver, (min - panX) * 0.45f);
        }
        if (contentH <= getHeight()) {
            panY = Math.max(0f, (getHeight() - contentH) / 2f);
        } else {
            float min = getHeight() - contentH;
            if (panY > 0) panY = Math.min(maxOver, panY * 0.45f);
            else if (panY < min) panY = min - Math.min(maxOver, (min - panY) * 0.45f);
        }
    }

    private void springBackToBounds() {
        float s = scale();
        float targetX = panX, targetY = panY;
        float contentW = pageW * s;
        float contentH = pageH * s;
        if (contentW <= getWidth()) targetX = (getWidth() - contentW) / 2f;
        else targetX = Math.max(getWidth() - contentW, Math.min(0f, panX));
        if (contentH <= getHeight()) targetY = Math.max(0f, (getHeight() - contentH) / 2f);
        else targetY = Math.max(getHeight() - contentH, Math.min(0f, panY));
        if (Math.abs(targetX - panX) > 0.5f || Math.abs(targetY - panY) > 0.5f) {
            animateZoom(zoom, targetX, targetY);
        }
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
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true);
            if (zoomAnimator != null) zoomAnimator.cancel();
        }
        scaler.onTouchEvent(event);
        gesture.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            if (!scaling && zoom > 1.01f) springBackToBounds();
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        drawBackdrop(canvas);
        if (bitmap == null) return;
        float s = scale();
        canvas.save();
        canvas.translate(panX, panY);
        canvas.scale(s, s);

        // Soft shadow + rounded page
        float radius = 6f / Math.max(0.2f, s) * fitScale();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x66000000);
        tmpRect.set(1.5f, 3f, pageW + 1.5f, pageH + 3f);
        canvas.drawRoundRect(tmpRect, radius, radius, paint);
        paint.setColor(0x33000000);
        tmpRect.set(0.7f, 1.4f, pageW + 0.7f, pageH + 1.4f);
        canvas.drawRoundRect(tmpRect, radius, radius, paint);

        destRect.set(0, 0, pageW, pageH);
        canvas.save();
        clipPath.reset();
        clipPath.addRoundRect(destRect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clipPath);
        paint.setColor(Color.WHITE);
        canvas.drawRect(destRect, paint);
        if (fadeFromBitmap != null && fadeAlpha < 1f) {
            paint.setAlpha(255);
            canvas.drawBitmap(fadeFromBitmap, null, destRect, paint);
            paint.setAlpha((int) (fadeAlpha * 255));
            canvas.drawBitmap(bitmap, null, destRect, paint);
            paint.setAlpha(255);
        } else {
            canvas.drawBitmap(bitmap, null, destRect, paint);
        }
        canvas.restore();

        // Queued edits: subtle outline only. The edited text itself is
        // already in the WYSIWYG bitmap — never drawn over originals.
        for (PdfEngine.Edit e : edits) drawEditOutline(canvas, e, s);

        // Tappable block highlights
        if (showBlocks) {
            for (PdfEngine.TextBlock b : blocks) {
                if (isEdited(b)) continue;
                float top = b.topFromTop(pageH);
                boolean sel = b == selected;
                tmpRect.set(b.x - 1.5f, top - 1f, b.x + b.width + 1.5f,
                        top + b.height * 1.15f + 1f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(sel ? 0x330A84FF : 0x1A0A84FF);
                canvas.drawRoundRect(tmpRect, 2.5f, 2.5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth((sel ? 1.7f : 0.8f) / s * fitScale());
                paint.setColor(sel ? 0xFF0A84FF : 0x660A84FF);
                canvas.drawRoundRect(tmpRect, 2.5f, 2.5f, paint);
                if (sel) drawSelectionChrome(canvas, b, top, s);
            }
        }
        canvas.restore();
    }

    private void drawBackdrop(Canvas canvas) {
        // Subtle dotted workspace backdrop; no allocations, cheap points.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(darkTheme ? 0xFF2C2C2E : 0xFFE3E3E8);
        float step = 30f * getResources().getDisplayMetrics().density;
        float r = 1.6f * getResources().getDisplayMetrics().density;
        for (float y = step; y < getHeight(); y += step) {
            for (float x = step; x < getWidth(); x += step) {
                canvas.drawCircle(x, y, r, paint);
            }
        }
    }

    private void drawSelectionChrome(Canvas canvas, PdfEngine.TextBlock b, float top, float s) {
        // Corner handles
        float hr = 3.2f / s * fitScale();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF0A84FF);
        canvas.drawCircle(b.x - 1.5f, top - 1f, hr, paint);
        canvas.drawCircle(b.x + b.width + 1.5f, top - 1f, hr, paint);
        canvas.drawCircle(b.x - 1.5f, top + b.height * 1.15f + 1f, hr, paint);
        canvas.drawCircle(b.x + b.width + 1.5f, top + b.height * 1.15f + 1f, hr, paint);
        // Font + language chip above the block (iOS blue pill)
        String label = b.fontExactName != null && !b.fontExactName.isEmpty()
                ? b.fontExactName : b.fontName;
        int plus = label.indexOf('+');
        if (plus == 6) label = label.substring(7);
        if (b.languageNative != null && !b.languageNative.isEmpty()) {
            label = b.languageNative + " · " + label;
        }
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textPaint.setTextSize(10.5f / s * fitScale());
        float tw = textPaint.measureText(label);
        float pad = 5f / s * fitScale();
        float chipH = 16f / s * fitScale();
        float chipY = top - chipH - 5f / s * fitScale();
        if (chipY < 2f) chipY = top + b.height * 1.15f + 5f / s * fitScale();
        tmpRect.set(b.x - 1.5f, chipY, b.x - 1.5f + tw + pad * 2, chipY + chipH);
        paint.setColor(0xFF0A84FF);
        canvas.drawRoundRect(tmpRect, chipH / 2f, chipH / 2f, paint);
        textPaint.setColor(Color.WHITE);
        canvas.drawText(label, b.x - 1.5f + pad, chipY + chipH * 0.72f, textPaint);
    }

    private boolean isEdited(PdfEngine.TextBlock b) {
        for (PdfEngine.Edit e : edits) {
            if (e.type != PdfEngine.Edit.ADD
                    && Math.abs(e.x - b.x) < 1f
                    && Math.abs(e.baselineY - b.baselineY) < 1f) return true;
        }
        return false;
    }

    private void drawEditOutline(Canvas canvas, PdfEngine.Edit e, float s) {
        // Outline only — edited glyphs come from the WYSIWYG preview
        // bitmap. Drawing text here caused old+new overlap (fixed v2.1).
        float baselineFromTop = pageH - e.baselineY;
        float top = baselineFromTop - e.fontSize * 1.04f;
        float w = e.type == PdfEngine.Edit.ADD
                ? Math.max(e.width, e.newText.length() * e.fontSize * 0.5f)
                : e.width;
        tmpRect.set(e.x - 1.5f, top, e.x + w + 1.5f,
                baselineFromTop + e.fontSize * 0.28f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.1f / s * fitScale());
        paint.setColor(e.type == PdfEngine.Edit.DELETE ? 0xFFFF453A : 0xFF30D158);
        canvas.drawRoundRect(tmpRect, 2.5f, 2.5f, paint);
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
