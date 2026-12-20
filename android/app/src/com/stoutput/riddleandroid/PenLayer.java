package com.stoutput.riddleandroid;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.lang.reflect.Method;

/** Adapter for the tablet's e-ink handwriting surface. All calls are on the UI thread. */
final class PenLayer {
    private static final int A2_MODE = 8;
    private static final int PEN_NIB = 4;
    private static final int DRAW_BOTH = 3;
    private final SurfaceView view;
    private final Object hand;
    private final Method autoWrite, setPen, invalidate;
    private final Method updatePenStatus, setDelayRefresh, setUpdateMode;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private boolean armed, released, bound;
    private boolean penActive;
    private float eraserWidth;
    private Object eraserPen;
    private Method eraserTouch;
    private boolean eraserFailed;
    private Object upload, fbPaint;
    private Method createBuffer, destroyBuffer, lockBuffer, unlockBuffer, drawGraphic, setDrawTarget, setPostMode;
    private int uploadWidth, uploadHeight;
    private boolean mirrorUnavailable;

    static PenLayer create(Context context) {
        try {
            return new PenLayer(context);
        } catch (Throwable e) {
            Logs.i("Hardware pen unavailable: " + e);
            return null;
        }
    }

    private PenLayer(Context context) throws Exception {
        Class<?> surfaceClass = Class.forName("android.eink.view.HWSurfaceView");
        Class<?> handClass = Class.forName("android.eink.view.IFBHandSurface");
        Class<?> device = Class.forName("android.eink.EPDCDevice");
        view = (SurfaceView) surfaceClass.getConstructor(Context.class).newInstance(context);
        hand = surfaceClass.getMethod("getFBSurface").invoke(view);
        if (hand == null) throw new IllegalStateException("no handwriting surface");
        handClass.getMethod("setAhwToolTypes", int[].class).invoke(hand, new int[]{MotionEvent.TOOL_TYPE_STYLUS});
        autoWrite = handClass.getMethod("setAutoHandWrite", boolean.class);
        setPen = handClass.getMethod("setAhwPen", int.class, float.class, int.class);
        invalidate = handClass.getMethod("invalidate", int.class, int.class, int.class, int.class, int.class);
        updatePenStatus = device.getMethod("updatePenStatus", int.class);
        setDelayRefresh = device.getMethod("setDelayRefreshInterval", int.class);
        setUpdateMode = Class.forName("android.eink.api.ViewAPI").getMethod("setUpdateMode", android.view.View.class, int.class);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
    }

    SurfaceView view() { return view; }
    boolean ready() { return bound && !released && view.getHolder().getSurface().isValid(); }

    void setPenWidths(float width, float eraseWidth) {
        if (eraseWidth != eraserWidth) eraserPen = null;
        eraserWidth = eraseWidth;
        try { setPen.invoke(hand, PEN_NIB, width, Color.BLACK); }
        catch (Exception e) { Logs.e("Cannot set hardware nib", e); }
    }

    void arm() {
        if (released || !ready() || armed) return;
        try {
            autoWrite.invoke(hand, true);
            armed = true;
            Logs.i("Hardware pen armed");
        } catch (Exception e) { Logs.e("Cannot arm hardware pen", e); }
    }

    boolean isArmed() { return armed; }

    void setPenActive(boolean active) {
        if (released || (!active && !penActive)) return;
        try {
            if (active != penActive) setDelayRefresh.invoke(null, active ? 600 : -1);
            updatePenStatus.invoke(null, active ? 1 : 0);
            penActive = active;
        } catch (Exception e) { Logs.e("Cannot update panel pen status", e); }
    }

    void disarm() {
        setPenActive(false);
        if (!armed) return;
        try {
            autoWrite.invoke(hand, false);
            setDelayRefresh.invoke(null, -1);
        } catch (Exception e) { Logs.e("Cannot disarm hardware pen", e); }
        armed = false;
    }

    /** Preview the engine's 22-pixel-radius erase with a solid white hardware nib. */
    boolean previewEraser(int action, float x, float y) {
        if (!ready() || eraserFailed) return false;
        try {
            if (eraserPen == null) {
                Class<?> type = Class.forName("android.eink.view.HandPen");
                eraserPen = type.getConstructor(int.class, boolean.class).newInstance(PEN_NIB, true);
                type.getMethod("setSurfaceBoard", Class.forName("android.eink.view.ISurface")).invoke(eraserPen, hand);
                type.getMethod("setStrokeColor", int.class).invoke(eraserPen, Color.WHITE);
                type.getMethod("setStrokeWidth", float.class).invoke(eraserPen, eraserWidth);
                Logs.i("Eraser nib color=" + type.getMethod("getStrokeColor").invoke(eraserPen)
                        + " width=" + type.getMethod("getStrokeWidth").invoke(eraserPen));
                eraserTouch = type.getMethod("onTouchEvent", int.class, float.class, float.class, long.class, float.class);
                Logs.i("Hardware eraser preview available");
            }
            eraserTouch.invoke(eraserPen, action, x, y, SystemClock.uptimeMillis(), 1f);
            return true;
        } catch (Exception e) {
            eraserFailed = true;
            Logs.e("Hardware eraser preview failed; using page erasing", e);
            return false;
        }
    }

    boolean render(Bitmap bitmap, Rect page, Rect dirty, boolean syncHardware) {
        if (released || !view.getHolder().getSurface().isValid()) return false;
        SurfaceHolder holder = view.getHolder();
        Canvas canvas = null;
        try {
            setUpdateMode.invoke(null, view, A2_MODE);
            canvas = holder.lockCanvas(dirty);
            if (canvas == null) return false;
            canvas.drawBitmap(bitmap, null, page, paint);
            holder.unlockCanvasAndPost(canvas);
            canvas = null;
            if (!bound) {
                bound = true;
                Logs.i("Hardware handwriting surface ready");
            }
            // Pen handoffs and page resets must update both drawing targets.
            if (syncHardware) {
                mirror(bitmap, page, dirty);
                invalidate.invoke(hand, dirty.left, dirty.top, dirty.right, dirty.bottom, A2_MODE);
            }
            return true;
        } catch (Exception e) {
            Logs.e("Cannot post the e-ink page", e);
            return false;
        } finally {
            if (canvas != null) {
                try { holder.unlockCanvasAndPost(canvas); }
                catch (Exception e) { Logs.e("Cannot release the page canvas", e); }
            }
        }
    }

    private void mirror(Bitmap bitmap, Rect page, Rect dirty) {
        if (mirrorUnavailable) return;
        try {
            if (createBuffer == null) {
                Class<?> buffer = Class.forName("android.eink.view.GraphicBuffer");
                Class<?> paintClass = Class.forName("android.eink.view.FBPaint");
                createBuffer = buffer.getMethod("create", int.class, int.class, int.class, int.class);
                destroyBuffer = buffer.getMethod("destroy");
                lockBuffer = buffer.getMethod("lockCanvas");
                unlockBuffer = buffer.getMethod("unlockCanvasAndPost", Canvas.class);
                fbPaint = paintClass.getConstructor().newInstance();
                setDrawTarget = paintClass.getMethod("setDrawTarget", int.class);
                setPostMode = paintClass.getMethod("setPostMode", int.class);
                drawGraphic = Class.forName("android.eink.view.IFBHandSurface").getMethod("drawGraphic", buffer, Rect.class, RectF.class, paintClass);
            }
            int w = dirty.width(), h = dirty.height();
            if (upload == null || w > uploadWidth || h > uploadHeight) {
                if (upload != null) destroyBuffer.invoke(upload);
                upload = createBuffer.invoke(null, w, h, 1, 51);
                if (upload == null) throw new IllegalStateException("no graphic buffer");
                uploadWidth = w;
                uploadHeight = h;
            }
            Canvas canvas = (Canvas) lockBuffer.invoke(upload);
            if (canvas == null) throw new IllegalStateException("cannot lock graphic buffer");
            canvas.save();
            canvas.clipRect(0, 0, w, h);
            canvas.translate(-dirty.left, -dirty.top);
            canvas.drawBitmap(bitmap, null, page, paint);
            canvas.restore();
            unlockBuffer.invoke(upload, canvas);
            setDrawTarget.invoke(fbPaint, DRAW_BOTH);
            setPostMode.invoke(fbPaint, A2_MODE);
            drawGraphic.invoke(hand, upload, new Rect(0, 0, w, h), new RectF(dirty), fbPaint);
        } catch (Exception e) {
            mirrorUnavailable = true;
            Logs.e("Cannot synchronize the hardware ink plane", e);
        }
    }

    void release() {
        disarm();
        released = true;
        if (upload != null && destroyBuffer != null) {
            try { destroyBuffer.invoke(upload); } catch (Exception e) { Logs.e("Cannot release graphic buffer", e); }
        }
        upload = null;
    }
}
