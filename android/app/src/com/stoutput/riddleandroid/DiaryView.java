package com.stoutput.riddleandroid;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewConfiguration;



/** Input, fast hardware-ink preview, and the engine's authoritative page. */
public final class DiaryView extends View {
    private static final int PAGE_W = 1620;
    private static final int PAGE_H = 2160;
    private static final int TOUCH_PRESSURE = 1200;
    private static final long HOLD_MS = 1500;
    // Keep the fast pen path active through the engine's entire idle window (IDLE_COMMIT).
    private static final long PEN_HANDOFF_MS = 2800;
    private static final int ERASER_RADIUS = 22;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Bitmap page = Bitmap.createBitmap(PAGE_W, PAGE_H, Bitmap.Config.RGB_565);
    private final int[] pixels = new int[PAGE_W * PAGE_H];
    private final int[] frameBounds = new int[6];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Rect pageRect = new Rect();
    private final Rect pendingDirty = new Rect();
    private final Rect hardwareDirty = new Rect();
    private final int tapSlop;
    private final StrokeBuffer pending = new StrokeBuffer(this::sendPoint);
    private float scaleX = 1f, scaleY = 1f;
    private PenLayer penLayer;
    private boolean frameValid, pushQueued, paused;
    private boolean hardwareSession, hardwareEraser, repaintEntirePage;
    private int handoffSequence, waitingFor;
    private boolean syncHardware;
    private boolean reconcileOnLift;
    private boolean down, moved, sentStroke, holdOpened, strokePen, strokeEraser;
    private int pointerId = -1, deviceId = -1, lastPressure;
    private float startX, startY, lastX, lastY;
    private Runnable onHoldForSettings;

    private final Runnable push = () -> {
        pushQueued = false;
        pushPage();
    };
    private final Runnable handoff = this::endHardwareSession;
    private final Runnable penKeepAlive = new Runnable() {
        @Override public void run() {
            if (!hardwareSession || hardwareEraser || penLayer == null) return;
            penLayer.setPenActive(true);
            handler.postDelayed(this, 200);
        }
    };
    private final Runnable hold = () -> {
        if (!down || moved || holdOpened) return;
        holdOpened = true;
        if (hardwareEraser) penLayer.previewEraser(MotionEvent.ACTION_CANCEL, lastX, lastY);
        hardwareEraser = false;
        if (nativeReady) nativeSetContact(false);
        endHardwareSession();
        if (onHoldForSettings != null) onHoldForSettings.run();
    };

    public DiaryView(Context context) {
        super(context);
        tapSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        page.eraseColor(Color.WHITE);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    void setOnHoldForSettings(Runnable callback) {
        onHoldForSettings = callback;
    }

    void setPenLayer(PenLayer layer) {
        penLayer = layer;
        layer.view().getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder holder) { refresh(); }
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                setSurfaceSize(width, height);
                refresh();
            }
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (down) finishStroke(true);
                endHardwareSession();
                layer.disarm();
            }
        });
        // MainActivity already captured this event. Keep the surface as the
        // gesture target without sending duplicate samples to the engine.
        layer.view().setOnTouchListener((view, event) -> true);
        layer.view().setOnHoverListener((view, event) -> onHoverEvent(event));
        layer.view().addOnLayoutChangeListener((view, left, top, right, bottom, ol, ot, or, ob) ->
                setSurfaceSize(right - left, bottom - top));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        setSurfaceSize(w, h);
    }

    private void setSurfaceSize(int w, int h) {
        if (w <= 0 || h <= 0) return;
        pageRect.set(0, 0, w, h);
        scaleX = w / (float) PAGE_W;
        scaleY = h / (float) PAGE_H;
        if (penLayer != null) penLayer.setPenWidths(7f * scaleX, 2f * ERASER_RADIUS * scaleX);
        refresh();
    }

    private Rect pullFrame() {
        if (!nativeReady || !nativeCopyPixels(pixels, frameBounds)) return null;
        if (waitingFor != 0 && frameBounds[4] == waitingFor) {
            waitingFor = 0;
            syncHardware = true;
        }
        int x = frameBounds[0], y = frameBounds[1], w = frameBounds[2], h = frameBounds[3];
        if (w == 0 || h == 0) return null;
        page.setPixels(pixels, 0, w, x, y, w, h);
        // Full-page frames include the final fade. Replace the pen preview
        // too, even when the last pen-up was acknowledged before the fade.
        if (frameValid && w == PAGE_W && h == PAGE_H) syncHardware = true;
        frameValid = true;
        Rect dirty = new Rect((int) Math.floor(x * scaleX) - 1, (int) Math.floor(y * scaleY) - 1,
                (int) Math.ceil((x + w) * scaleX) + 1, (int) Math.ceil((y + h) * scaleY) + 1);
        if (!dirty.intersect(pageRect)) dirty.setEmpty();
        return dirty;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        pullFrame();
        if (frameValid) canvas.drawBitmap(page, null, pageRect, paint);
    }

    @Override public void postInvalidateOnAnimation() {
        if (penLayer == null) {
            super.postInvalidateOnAnimation();
        } else {
            handler.post(this::requestPush);
        }
    }

    private void requestPush() {
        if (paused || hardwareSession || pushQueued) return;
        if (penLayer == null) {
            super.postInvalidateOnAnimation();
            return;
        }
        pushQueued = true;
        handler.post(push);
    }

    private void refresh() {
        repaintEntirePage = true;
        requestPush();
    }

    private void pushPage() {
        if (paused || hardwareSession || penLayer == null || pageRect.isEmpty()) return;
        Rect frame = pullFrame();
        if (frame != null) {
            pendingDirty.union(frame);
        }
        if (waitingFor != 0) return;
        if (repaintEntirePage) pendingDirty.set(pageRect);
        if (pendingDirty.isEmpty() || !frameValid) return;
        if (penLayer.render(page, pageRect, new Rect(pendingDirty), syncHardware)) {
            syncHardware = false;
            pendingDirty.setEmpty();
            repaintEntirePage = false;
            // Arming before the next contact gives the very first pen stroke
            // the same low-latency hardware path as the rest of the sentence.
            if (!(down && strokeEraser)) penLayer.arm();
        } else {
            pushQueued = true;
            handler.postDelayed(push, 40);
        }
    }

    private static boolean penType(int tool) {
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER;
    }

    private static boolean penEvent(MotionEvent event, int index) {
        int tool = event.getToolType(index);
        return penType(tool) || (tool == MotionEvent.TOOL_TYPE_UNKNOWN
                && event.isFromSource(InputDevice.SOURCE_STYLUS));
    }

    @Override public boolean onHoverEvent(MotionEvent event) {
        if (event.getPointerCount() > 0 && penEvent(event, 0)) {
            if (!down && penLayer != null) penLayer.arm();
            return true;
        }
        return super.onHoverEvent(event);
    }

    private void beginHardwareSession(boolean eraser, float x, float y) {
        if (penLayer == null || !penLayer.ready()) return;
        handler.removeCallbacks(handoff);
        if (hardwareSession && !eraser && !hardwareEraser) {
            // The keep-alive is still running. No vendor calls or surface
            // handoff on the first sample of a continuation stroke.
            markHardwareDirty(x, y);
            return;
        }
        if (eraser) {
            endHardwareSession();
            penLayer.disarm();
            hardwareEraser = penLayer.previewEraser(MotionEvent.ACTION_DOWN, x, y);
            if (!hardwareEraser) return;
        } else {
            penLayer.arm();
            if (!penLayer.isArmed()) return;
            penLayer.setPenActive(true);
        }
        hardwareSession = true;
        if (nativeReady) nativeSetHardwareWriting(0);
        if (!eraser) {
            handler.removeCallbacks(penKeepAlive);
            handler.postDelayed(penKeepAlive, 200);
        }
        markHardwareDirty(x, y);
    }

    private void markHardwareDirty(float x, float y) {
        if (!hardwareSession) return;
        int margin = (int) Math.ceil((strokeEraser ? ERASER_RADIUS : 8) * Math.max(scaleX, scaleY)) + 4;
        Rect rect = new Rect((int) x - margin, (int) y - margin, (int) x + margin + 1, (int) y + margin + 1);
        if (rect.intersect(pageRect)) hardwareDirty.union(rect);
    }

    private void endHardwareSession() {
        handler.removeCallbacks(handoff);
        handler.removeCallbacks(penKeepAlive);
        if (!hardwareSession) return;
        hardwareSession = false;
        if (penLayer != null) penLayer.setPenActive(false);
        pendingDirty.union(hardwareDirty);
        hardwareDirty.setEmpty();
        // An older pending frame must never overwrite newer hardware ink.
        if (nativeReady) {
            if (++handoffSequence == 0) handoffSequence++;
            waitingFor = handoffSequence;
            nativeSetHardwareWriting(waitingFor);
        }
    }

    private int pressure(MotionEvent event, int index, int history) {
        if (!strokePen || strokeEraser) return TOUCH_PRESSURE;
        float p = history < 0 ? event.getPressure(index) : event.getHistoricalPressure(index, history);
        int value = Math.round(p * 4096f);
        return value >= 40 ? value : lastPressure;
    }

    private void sendPoint(float vx, float vy, int pressure) {
        int x = Math.round(vx / scaleX), y = Math.round(vy / scaleY);
        if (x < 0 || y < 0 || x >= PAGE_W || y >= PAGE_H) return;
        // The hardware layer accepts stylus input only. End its current
        // session for finger ink, but leave it armed for the next pen down.
        if (!strokePen && hardwareSession) endHardwareSession();
        // The buffer replays the original down point once motion confirms
        // writing. A stationary tap can still dismiss the guide without ink.
        int action = !sentStroke && moved ? 2 : 0;
        if (nativeReady) nativeInput(action, x, y, pressure, strokeEraser ? 1 : 0);
        sentStroke = true;
        lastPressure = pressure;
    }

    private void beginStroke(MotionEvent event, int index) {
        down = true;
        moved = false;
        sentStroke = false;
        holdOpened = false;
        pointerId = event.getPointerId(index);
        deviceId = event.getDeviceId();
        int type = event.getToolType(index);
        strokePen = penEvent(event, index);
        strokeEraser = type == MotionEvent.TOOL_TYPE_ERASER || (event.getButtonState() &
                (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0;
        boolean history = event.getHistorySize() > 0;
        startX = lastX = history ? event.getHistoricalX(index, 0) : event.getX(index);
        startY = lastY = history ? event.getHistoricalY(index, 0) : event.getY(index);
        lastPressure = TOUCH_PRESSURE;
        pending.reset();
        pending.add(startX, startY, pressure(event, index, history ? 0 : -1));
        if (nativeReady) nativeSetContact(true);
        // Keep the hardware plane through successive lifts, even when the
        // first stroke cleared an old reply in the native page.
        reconcileOnLift = strokePen && frameBounds[5] != 0;
        if (strokePen) beginHardwareSession(strokeEraser, startX, startY);
        handler.removeCallbacks(hold);
        handler.postDelayed(hold, HOLD_MS);
    }

    private void moveStroke(MotionEvent event, int index) {
        for (int i = 0; i < event.getHistorySize(); i++) {
            movePoint(event.getHistoricalX(index, i), event.getHistoricalY(index, i), pressure(event, index, i));
        }
        movePoint(event.getX(index), event.getY(index), pressure(event, index, -1));
    }

    private void movePoint(float x, float y, int p) {
        // Touch slop is sized for fingers. A nib starts writing much sooner.
        if (!moved && Math.hypot(x - startX, y - startY) > (strokePen ? 4f : tapSlop)) {
            moved = true;
            handler.removeCallbacks(hold);
            pending.flush();
        }
        if (moved) {
            sendPoint(x, y, p);
        } else {
            pending.add(x, y, p);
        }
        if (hardwareEraser && !penLayer.previewEraser(MotionEvent.ACTION_MOVE, x, y)) {
            hardwareEraser = false;
            endHardwareSession();
        }
        markHardwareDirty(x, y);
        lastX = x;
        lastY = y;
    }

    private void finishStroke(boolean cancel) {
        handler.removeCallbacks(hold);
        // A stationary palm between words must not disarm the pen.
        if (!holdOpened && !cancel && (strokePen || !hardwareSession)) pending.flush();
        pending.reset();
        if (sentStroke && nativeReady) nativeInput(1, 0, 0, 0, 0);
        if (nativeReady) nativeSetContact(false);
        if (hardwareEraser) {
            penLayer.previewEraser(cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, lastX, lastY);
            hardwareEraser = false;
            endHardwareSession();
        } else if (hardwareSession) {
            handler.removeCallbacks(handoff);
            handler.postDelayed(handoff, holdOpened || reconcileOnLift ? 0 : PEN_HANDOFF_MS);
        }
        down = false;
        pointerId = deviceId = -1;
        sentStroke = false;
        holdOpened = false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            // Give the pen priority over palm contact, even across input devices.
            int index = event.getActionIndex();
            boolean pen = penEvent(event, index);
            if (down && (pen && !strokePen || action == MotionEvent.ACTION_DOWN
                    && deviceId == event.getDeviceId() && (pen || !strokePen))) {
                finishStroke(!strokePen && pen);
            }
            if (!down) beginStroke(event, index);
            return true;
        }
        // Reacquire the pen if the digitizer began a batch without a DOWN.
        if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < event.getPointerCount(); i++) {
                if (!penEvent(event, i)) continue;
                if (down && strokePen && deviceId == event.getDeviceId()
                        && pointerId == event.getPointerId(i)) break;
                if (down) finishStroke(!strokePen);
                beginStroke(event, i);
                break;
            }
        }
        if (!down || deviceId != event.getDeviceId()) return true;
        if (action == MotionEvent.ACTION_CANCEL) {
            finishStroke(true);
            return true;
        }
        int index = event.findPointerIndex(pointerId);
        if (index < 0) return true;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!holdOpened) moveStroke(event, index);
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                && event.getPointerId(event.getActionIndex()) == pointerId) {
            if (!holdOpened) moveStroke(event, index);
            finishStroke(false);
        }
        return true;
    }

    void pauseInput() {
        paused = true;
        if (down) finishStroke(true);
        endHardwareSession();
        if (penLayer != null) penLayer.disarm();
        handler.removeCallbacks(push);
        pushQueued = false;
    }

    void resumeInput() {
        paused = false;
        if (penLayer != null) penLayer.arm();
        refresh();
    }

    void dispose() {
        pauseInput();
        handler.removeCallbacksAndMessages(null);
    }

    static boolean nativeReady;
    static {
        try { System.loadLibrary("riddle"); nativeReady = true; }
        catch (UnsatisfiedLinkError e) { Logs.e("could not load libriddle: " + e.getMessage()); }
    }
    static native boolean nativeCreate(String settings, DiaryView view, String dataDir, String cacheDir);
    static native void nativeStart();
    private static native boolean nativeCopyPixels(int[] out, int[] bounds);
    private static native void nativeSetContact(boolean down);
    private static native void nativeSetHardwareWriting(int sequence);
    static native void nativeInput(int action, int x, int y, int pressure, int tool);
    static native void nativeForget();
    static native void nativeDestroy();
    static native String nativeOracleTest(String pngPath, String settings);
}
