package com.epd.calendar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

final class PhotoEditorView extends View {
    interface Listener {
        void onEditChanged();
        void onEditFinished();
    }

    static final class EditorState {
        float scale = 1f;
        float rotation = 0f;
        float offsetX = 0f;
        float offsetY = 0f;
        boolean crop = true;

        void reset() {
            scale = 1f;
            rotation = 0f;
            offsetX = 0f;
            offsetY = 0f;
        }

        EditorState copy() {
            EditorState copy = new EditorState();
            copy.scale = scale;
            copy.rotation = rotation;
            copy.offsetX = offsetX;
            copy.offsetY = offsetY;
            copy.crop = crop;
            return copy;
        }
    }

    private static final float MIN_SCALE = 0.5f;
    private static final float MAX_SCALE = 12f;

    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrimPaint = new Paint();
    private final Path clipPath = new Path();
    private final RectF bounds = new RectF();
    private final float radius;
    private final int touchSlop;
    private final ScaleGestureDetector scaleDetector;

    private Bitmap source;
    private Bitmap result;
    private EditorState state = new EditorState();
    private Listener listener;
    private boolean showResult;
    private int targetWidth = PhotoCodec.WIDTH;
    private int targetHeight = PhotoCodec.HEIGHT;

    private float lastFocusX = Float.NaN;
    private float lastFocusY = Float.NaN;
    private float lastAngle;
    private boolean rotating;
    private boolean dragging;
    private boolean touching;
    private float lastX;
    private float lastY;
    private float inspectScale = 1f;
    private float inspectX;
    private float inspectY;

    PhotoEditorView(Context context) {
        super(context);
        radius = dp(12);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1));
        borderPaint.setColor(EpdViews.BORDER);
        hintPaint.setColor(EpdViews.MUTED);
        hintPaint.setTextSize(dp(14));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        scrimPaint.setColor(0x66f5f1e8);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                float focusX = detector.getFocusX();
                float focusY = detector.getFocusY();
                float moveX = 0, moveY = 0;
                if (!Float.isNaN(lastFocusX)) {
                    moveX = focusX - lastFocusX;
                    moveY = focusY - lastFocusY;
                }
                lastFocusX = focusX;
                lastFocusY = focusY;
                int width = Math.max(1, getWidth());
                int height = Math.max(1, getHeight());
                if (showResult) {
                    inspectScale = clamp(inspectScale * factor, 1f, 8f);
                    inspectX = clampOffset(inspectX + moveX / width, inspectScale);
                    inspectY = clampOffset(inspectY + moveY / height, inspectScale);
                } else {
                    state.scale = clamp(state.scale * factor, MIN_SCALE, MAX_SCALE);
                    state.offsetX = clampOffset(state.offsetX + moveX / width, state.scale);
                    state.offsetY = clampOffset(state.offsetY + moveY / height, state.scale);
                    notifyChanged();
                }
                invalidate();
                return true;
            }

            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                lastFocusX = detector.getFocusX();
                lastFocusY = detector.getFocusY();
                return true;
            }
        });
    }

    void setTargetSize(int width, int height) {
        targetWidth = Math.max(1, width);
        targetHeight = Math.max(1, height);
        requestLayout();
        invalidate();
    }

    void setState(EditorState state) {
        this.state = state == null ? new EditorState() : state;
        invalidate();
    }

    EditorState state() { return state; }

    void setSource(Bitmap bitmap) {
        source = bitmap;
        invalidate();
    }

    void setResult(Bitmap bitmap) {
        result = bitmap;
        invalidate();
    }

    void setShowResult(boolean show) {
        showResult = show;
        inspectScale = 1f;
        inspectX = 0;
        inspectY = 0;
        invalidate();
    }

    void setListener(Listener value) { listener = value; }

    boolean isInteracting() { return touching; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int maxWidth = MeasureSpec.getSize(widthSpec);
        if (maxWidth <= 0) maxWidth = Math.round(dp(320));
        int height = Math.round(maxWidth * targetHeight / (float) targetWidth);
        int maxHeight = Math.round(dp(360));
        int width = maxWidth;
        if (height > maxHeight) {
            height = maxHeight;
            width = Math.round(height * targetWidth / (float) targetHeight);
        }
        setMeasuredDimension(Math.max(1, width), Math.max(1, height));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        bounds.set(0, 0, width, height);
        clipPath.reset();
        clipPath.addRoundRect(bounds, radius, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clipPath);
        canvas.drawColor(Color.WHITE);
        if (source != null) {
            if (showResult && result != null) {
                canvas.drawBitmap(result, inspectMatrix(width, height), bitmapPaint);
            } else {
                canvas.drawBitmap(source, displayMatrix(width, height), bitmapPaint);
                if (showResult) {
                    canvas.drawRect(bounds, scrimPaint);
                    canvas.drawText("正在生成墨屏效果…", width / 2f,
                            height / 2f + hintPaint.getTextSize() / 3f, hintPaint);
                }
            }
        }
        canvas.restore();
        canvas.drawRoundRect(bounds, radius, radius, borderPaint);
    }

    private Matrix displayMatrix(int width, int height) {
        return buildMatrix(source.getWidth(), source.getHeight(), width, height, state);
    }

    private Matrix inspectMatrix(int width, int height) {
        int imageWidth = result.getWidth();
        int imageHeight = result.getHeight();
        float base = Math.min(width / (float) imageWidth, height / (float) imageHeight);
        Matrix matrix = new Matrix();
        matrix.postTranslate(-imageWidth / 2f, -imageHeight / 2f);
        matrix.postScale(base * inspectScale, base * inspectScale);
        matrix.postTranslate(width / 2f + inspectX * width, height / 2f + inspectY * height);
        return matrix;
    }

    static Matrix buildMatrix(int sourceWidth, int sourceHeight, int width, int height,
                              EditorState state) {
        float base = state.crop
                ? Math.max(width / (float) sourceWidth, height / (float) sourceHeight)
                : Math.min(width / (float) sourceWidth, height / (float) sourceHeight);
        Matrix matrix = new Matrix();
        matrix.postTranslate(-sourceWidth / 2f, -sourceHeight / 2f);
        matrix.postScale(base * state.scale, base * state.scale);
        matrix.postRotate(state.rotation);
        matrix.postTranslate(width / 2f + state.offsetX * width, height / 2f + state.offsetY * height);
        return matrix;
    }

    static Bitmap renderTarget(Bitmap source, EditorState state, int width, int height) {
        Bitmap target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(target);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        canvas.drawBitmap(source, buildMatrix(source.getWidth(), source.getHeight(), width, height, state),
                paint);
        return target;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (source == null) return false;
        touching = event.getActionMasked() != MotionEvent.ACTION_UP
                && event.getActionMasked() != MotionEvent.ACTION_CANCEL;
        if (touching && getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        if (!touching && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);

        scaleDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                lastX = event.getX();
                lastY = event.getY();
                dragging = !showResult;
                rotating = false;
                lastFocusX = Float.NaN;
                lastFocusY = Float.NaN;
            }
            case MotionEvent.ACTION_POINTER_DOWN -> {
                dragging = false;
                if (!showResult) startRotation(event);
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!showResult) {
                    if (event.getPointerCount() >= 2) {
                        applyRotation(event);
                    } else if (dragging && !scaleDetector.isInProgress()) {
                        float dx = event.getX() - lastX;
                        float dy = event.getY() - lastY;
                        if (Math.abs(dx) + Math.abs(dy) > touchSlop) {
                            int width = Math.max(1, getWidth());
                            int height = Math.max(1, getHeight());
                            state.offsetX = clampOffset(state.offsetX + dx / width, state.scale);
                            state.offsetY = clampOffset(state.offsetY + dy / height, state.scale);
                            lastX = event.getX();
                            lastY = event.getY();
                            notifyChanged();
                            invalidate();
                        }
                    }
                } else if (event.getPointerCount() == 1 && !scaleDetector.isInProgress()) {
                    float dx = event.getX() - lastX;
                    float dy = event.getY() - lastY;
                    if (Math.abs(dx) + Math.abs(dy) > touchSlop) {
                        int width = Math.max(1, getWidth());
                        int height = Math.max(1, getHeight());
                        inspectX = clampOffset(inspectX + dx / width, inspectScale);
                        inspectY = clampOffset(inspectY + dy / height, inspectScale);
                        lastX = event.getX();
                        lastY = event.getY();
                        invalidate();
                    }
                }
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                rotating = false;
                if (event.getPointerCount() - 1 >= 1 && !showResult) {
                    int remaining = event.getActionIndex() == 0 ? 1 : 0;
                    lastX = event.getX(remaining);
                    lastY = event.getY(remaining);
                    dragging = true;
                }
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false;
                rotating = false;
                if (listener != null) listener.onEditFinished();
            }
            default -> {}
        }
        return true;
    }

    private void startRotation(MotionEvent event) {
        if (event.getPointerCount() < 2) return;
        lastAngle = angle(event.getX(0), event.getY(0), event.getX(1), event.getY(1));
        rotating = true;
    }

    private void applyRotation(MotionEvent event) {
        if (!rotating || event.getPointerCount() < 2) return;
        float angle = angle(event.getX(0), event.getY(0), event.getX(1), event.getY(1));
        float delta = angle - lastAngle;
        while (delta > 180) delta -= 360;
        while (delta < -180) delta += 360;
        lastAngle = angle;
        if (Math.abs(delta) > 15f) return;
        state.rotation = (state.rotation + delta) % 360f;
        notifyChanged();
        invalidate();
    }

    private void notifyChanged() {
        if (listener != null) listener.onEditChanged();
    }

    private static float angle(float x0, float y0, float x1, float y1) {
        return (float) Math.toDegrees(Math.atan2(y1 - y0, x1 - x0));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private float clampOffset(float value, float scale) {
        float limit = 0.5f + (scale - 1f) * 0.5f;
        return Math.max(-limit, Math.min(limit, value));
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}