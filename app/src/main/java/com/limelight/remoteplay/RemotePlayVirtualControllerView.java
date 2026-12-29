package com.limelight.remoteplay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-touch PlayStation virtual controller overlay for {@link RemotePlayStreamActivity}.
 *
 * <p>Automatically enabled when no hardware gamepad/DualSense controller is attached, and
 * manually toggleable from the streaming HUD. Renders crisp translucent PlayStation controls:
 * <ul>
 *   <li>Left &amp; Right floating/anchored thumbsticks (with deadzone + visual deflection)</li>
 *   <li>Directional D-Pad (Up / Down / Left / Right, supports diagonal sliding)</li>
 *   <li>PlayStation face buttons: △ (Triangle), ○ (Circle), × (Cross), □ (Square)</li>
 *   <li>Shoulder &amp; trigger buttons: L1, L2, R1, R2, plus L3 / R3</li>
 *   <li>Center system bar: Create/Share, Touchpad click, PS button, Options</li>
 * </ul>
 */
public class RemotePlayVirtualControllerView extends View {

    public interface Listener {
        void onVirtualControllerStateChanged(int buttons, int l2, int r2,
                                             int leftX, int leftY, int rightX, int rightY);
        void onCenterTapOutsideControls();
    }

    private static final int TRIGGER_L2_ID = -102;
    private static final int TRIGGER_R2_ID = -202;

    private static final class ButtonHitbox {
        final String label;
        final int buttonBit; // >0 for ChiakiNative.BUTTON_*, or TRIGGER_L2_ID / TRIGGER_R2_ID
        final int accentColor;
        final boolean pill;
        final RectF rect = new RectF();
        boolean pressed;

        ButtonHitbox(String label, int buttonBit, int accentColor, boolean pill) {
            this.label = label;
            this.buttonBit = buttonBit;
            this.accentColor = accentColor;
            this.pill = pill;
        }
    }

    private static final class StickState {
        float baseX, baseY, radius;
        float knobX, knobY;
        int pointerId = -1;
        int outX = 0, outY = 0;

        void reset() {
            pointerId = -1;
            knobX = baseX;
            knobY = baseY;
            outX = 0;
            outY = 0;
        }

        void update(float tx, float ty) {
            float dx = tx - baseX;
            float dy = ty - baseY;
            float dist = (float) Math.hypot(dx, dy);
            float maxR = Math.max(1f, radius);
            if (dist > maxR) {
                dx = dx * (maxR / dist);
                dy = dy * (maxR / dist);
            }
            knobX = baseX + dx;
            knobY = baseY + dy;
            float nx = dx / maxR;
            float ny = dy / maxR;
            if (Math.abs(nx) < 0.08f) nx = 0f;
            if (Math.abs(ny) < 0.08f) ny = 0f;
            outX = Math.round(Math.max(-1f, Math.min(1f, nx)) * 32767f);
            outY = Math.round(Math.max(-1f, Math.min(1f, ny)) * 32767f);
        }
    }

    @Nullable private Listener listener;

    private final List<ButtonHitbox> buttons = new ArrayList<>();
    private final RectF dpadBounds = new RectF();
    private int dpadPointerId = -1;
    private int dpadMask = 0;

    private final StickState leftStick = new StickState();
    private final StickState rightStick = new StickState();
    private final SparseArray<ButtonHitbox> activeButtonPointers = new SparseArray<>();

    private float tapDownX, tapDownY;
    private long tapDownMs;
    private boolean trackingCenterTap;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint symbolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path symbolPath = new Path();
    private final RectF dpadHorizRect = new RectF();
    private final RectF dpadVertRect = new RectF();
    private final RectF dpadHighlightRect = new RectF();
    private final float density;

    private int lastButtons = -1, lastL2 = -1, lastR2 = -1;
    private int lastLX = 0, lastLY = 0, lastRX = 0, lastRY = 0;

    public RemotePlayVirtualControllerView(@NonNull Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(false);

        strokePaint.setStyle(Paint.Style.STROKE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        symbolPaint.setStyle(Paint.Style.STROKE);
        symbolPaint.setStrokeCap(Paint.Cap.ROUND);
        symbolPaint.setStrokeJoin(Paint.Join.ROUND);

        // Shoulder & trigger buttons
        buttons.add(new ButtonHitbox("L2", TRIGGER_L2_ID, 0xFF9EB4FF, true));
        buttons.add(new ButtonHitbox("L1", ChiakiNative.BUTTON_L1, 0xFF9EB4FF, true));
        buttons.add(new ButtonHitbox("R2", TRIGGER_R2_ID, 0xFF9EB4FF, true));
        buttons.add(new ButtonHitbox("R1", ChiakiNative.BUTTON_R1, 0xFF9EB4FF, true));

        // Stick clicks
        buttons.add(new ButtonHitbox("L3", ChiakiNative.BUTTON_L3, 0xFFB8C0CC, false));
        buttons.add(new ButtonHitbox("R3", ChiakiNative.BUTTON_R3, 0xFFB8C0CC, false));

        // Face buttons (classic PlayStation palette)
        buttons.add(new ButtonHitbox("△", ChiakiNative.BUTTON_PYRAMID, 0xFF4CE0B3, false));
        buttons.add(new ButtonHitbox("○", ChiakiNative.BUTTON_MOON, 0xFFFF6B6B, false));
        buttons.add(new ButtonHitbox("×", ChiakiNative.BUTTON_CROSS, 0xFF7CA7FF, false));
        buttons.add(new ButtonHitbox("□", ChiakiNative.BUTTON_BOX, 0xFFE683D9, false));

        // Center bar: Share, Touchpad, PS, Options
        buttons.add(new ButtonHitbox("SHARE", ChiakiNative.BUTTON_SHARE, 0xFFD0D7E2, true));
        buttons.add(new ButtonHitbox("PAD", ChiakiNative.BUTTON_TOUCHPAD, 0xFFD0D7E2, true));
        buttons.add(new ButtonHitbox("PS", ChiakiNative.BUTTON_PS, 0xFF7CA7FF, false));
        buttons.add(new ButtonHitbox("OPT", ChiakiNative.BUTTON_OPTIONS, 0xFFD0D7E2, true));
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void resetAllInputs() {
        activeButtonPointers.clear();
        for (ButtonHitbox b : buttons) b.pressed = false;
        dpadPointerId = -1;
        dpadMask = 0;
        leftStick.reset();
        rightStick.reset();
        emitState(true);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        layoutControls(w, h);
    }

    private void layoutControls(int w, int h) {
        float dp = density;
        float padX = Math.max(dp * 18f, w * 0.03f);
        float topY = Math.max(dp * 18f, h * 0.06f);
        float bottomY = h - Math.max(dp * 18f, h * 0.055f);

        float shoulderW = Math.min(dp * 76f, w * 0.095f);
        float shoulderH = Math.min(dp * 38f, h * 0.095f);
        float gap = dp * 10f;

        // Top shoulders: L2, L1 on left; R1, R2 on right
        findButton("L2").rect.set(padX, topY, padX + shoulderW, topY + shoulderH);
        findButton("L1").rect.set(padX + shoulderW + gap, topY, padX + shoulderW * 2f + gap, topY + shoulderH);
        findButton("R2").rect.set(w - padX - shoulderW, topY, w - padX, topY + shoulderH);
        findButton("R1").rect.set(w - padX - shoulderW * 2f - gap, topY, w - padX - shoulderW - gap, topY + shoulderH);

        // D-pad (left upper-mid)
        float dpadSize = Math.min(dp * 136f, h * 0.34f);
        float dpadLeft = padX + dp * 6f;
        float dpadTop = Math.max(topY + shoulderH + dp * 20f, h * 0.25f);
        dpadBounds.set(dpadLeft, dpadTop, dpadLeft + dpadSize, dpadTop + dpadSize);

        // Face buttons diamond (right upper-mid)
        float faceBtnR = Math.min(dp * 28f, h * 0.072f);
        float faceSpread = faceBtnR * 1.92f;
        float faceCx = w - padX - faceSpread - faceBtnR - dp * 4f;
        float faceCy = dpadTop + dpadSize * 0.50f;
        setCircleRect(findButton("△").rect, faceCx, faceCy - faceSpread, faceBtnR);
        setCircleRect(findButton("○").rect, faceCx + faceSpread, faceCy, faceBtnR);
        setCircleRect(findButton("×").rect, faceCx, faceCy + faceSpread, faceBtnR);
        setCircleRect(findButton("□").rect, faceCx - faceSpread, faceCy, faceBtnR);

        // Left & right analog sticks (lower inner flanks so hands sit comfortably)
        float stickR = Math.min(dp * 58f, h * 0.145f);
        leftStick.radius = stickR;
        leftStick.baseX = dpadLeft + dpadSize + stickR * 0.55f;
        leftStick.baseY = bottomY - stickR;
        leftStick.reset();

        rightStick.radius = stickR;
        rightStick.baseX = faceCx - faceSpread * 0.55f - stickR * 0.55f;
        rightStick.baseY = bottomY - stickR;
        rightStick.reset();

        // Keep sticks separated if screen is narrow
        float minGap = stickR * 2.8f;
        if (rightStick.baseX - leftStick.baseX < minGap) {
            leftStick.baseX = padX + stickR + dp * 10f;
            rightStick.baseX = w - padX - stickR - dp * 10f;
            leftStick.reset();
            rightStick.reset();
        }

        // L3 / R3 small circles beside sticks
        float l3r = Math.min(dp * 20f, h * 0.052f);
        setCircleRect(findButton("L3").rect, leftStick.baseX - stickR * 1.25f, bottomY - l3r - dp * 4f, l3r);
        setCircleRect(findButton("R3").rect, rightStick.baseX + stickR * 1.25f, bottomY - l3r - dp * 4f, l3r);

        // Center bottom system row: SHARE | PAD | PS | OPT
        float centerY = bottomY - dp * 22f;
        float sysH = Math.min(dp * 32f, h * 0.08f);
        float shareW = dp * 56f;
        float padW = dp * 64f;
        float psR = Math.min(dp * 22f, h * 0.055f);
        float cx = w * 0.5f;
        float rowGap = dp * 10f;

        setCircleRect(findButton("PS").rect, cx, centerY, psR);
        findButton("PAD").rect.set(cx - psR - rowGap - padW, centerY - sysH * 0.5f, cx - psR - rowGap, centerY + sysH * 0.5f);
        findButton("SHARE").rect.set(cx - psR - rowGap * 2f - padW - shareW, centerY - sysH * 0.5f,
                cx - psR - rowGap * 2f - padW, centerY + sysH * 0.5f);
        findButton("OPT").rect.set(cx + psR + rowGap, centerY - sysH * 0.5f, cx + psR + rowGap + shareW, centerY + sysH * 0.5f);
    }

    private ButtonHitbox findButton(String label) {
        for (ButtonHitbox b : buttons) {
            if (label.equals(b.label)) return b;
        }
        return buttons.get(0);
    }

    private static void setCircleRect(RectF out, float cx, float cy, float r) {
        out.set(cx - r, cy - r, cx + r, cy + r);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float dp = density;

        drawDpad(canvas, dp);
        drawStick(canvas, leftStick, "L", dp);
        drawStick(canvas, rightStick, "R", dp);
        for (ButtonHitbox b : buttons) {
            drawButton(canvas, b, dp);
        }
    }

    private void drawDpad(Canvas canvas, float dp) {
        float cx = dpadBounds.centerX();
        float cy = dpadBounds.centerY();
        float armW = dpadBounds.width() * 0.34f;
        float halfW = armW * 0.5f;
        float r = dp * 9f;

        // Cross base
        fillPaint.setColor(0x52161A24);
        strokePaint.setColor(0x88CFD8E8);
        strokePaint.setStrokeWidth(dp * 1.4f);

        dpadHorizRect.set(dpadBounds.left, cy - halfW, dpadBounds.right, cy + halfW);
        dpadVertRect.set(cx - halfW, dpadBounds.top, cx + halfW, dpadBounds.bottom);
        canvas.drawRoundRect(dpadHorizRect, r, r, fillPaint);
        canvas.drawRoundRect(dpadVertRect, r, r, fillPaint);
        canvas.drawRoundRect(dpadHorizRect, r, r, strokePaint);
        canvas.drawRoundRect(dpadVertRect, r, r, strokePaint);

        // Highlight active direction(s)
        fillPaint.setColor(0xAA7CA7FF);
        if ((dpadMask & ChiakiNative.BUTTON_DPAD_UP) != 0) {
            dpadHighlightRect.set(cx - halfW, dpadBounds.top, cx + halfW, cy - halfW * 0.3f);
            canvas.drawRoundRect(dpadHighlightRect, r, r, fillPaint);
        }
        if ((dpadMask & ChiakiNative.BUTTON_DPAD_DOWN) != 0) {
            dpadHighlightRect.set(cx - halfW, cy + halfW * 0.3f, cx + halfW, dpadBounds.bottom);
            canvas.drawRoundRect(dpadHighlightRect, r, r, fillPaint);
        }
        if ((dpadMask & ChiakiNative.BUTTON_DPAD_LEFT) != 0) {
            dpadHighlightRect.set(dpadBounds.left, cy - halfW, cx - halfW * 0.3f, cy + halfW);
            canvas.drawRoundRect(dpadHighlightRect, r, r, fillPaint);
        }
        if ((dpadMask & ChiakiNative.BUTTON_DPAD_RIGHT) != 0) {
            dpadHighlightRect.set(cx + halfW * 0.3f, cy - halfW, dpadBounds.right, cy + halfW);
            canvas.drawRoundRect(dpadHighlightRect, r, r, fillPaint);
        }

        // Subtle directional chevrons
        textPaint.setColor(0xCCFFFFFF);
        textPaint.setTextSize(dp * 12f);
        float textOff = textPaint.getTextSize() * 0.36f;
        canvas.drawText("▲", cx, dpadBounds.top + armW * 0.5f + textOff, textPaint);
        canvas.drawText("▼", cx, dpadBounds.bottom - armW * 0.5f + textOff, textPaint);
        canvas.drawText("◀", dpadBounds.left + armW * 0.5f, cy + textOff, textPaint);
        canvas.drawText("▶", dpadBounds.right - armW * 0.5f, cy + textOff, textPaint);
    }

    private void drawStick(Canvas canvas, StickState stick, String tag, float dp) {
        // Outer ring
        fillPaint.setColor(stick.pointerId != -1 ? 0x5528344B : 0x44161A24);
        canvas.drawCircle(stick.baseX, stick.baseY, stick.radius, fillPaint);
        strokePaint.setColor(stick.pointerId != -1 ? 0xCC8FB4FF : 0x77CFD8E8);
        strokePaint.setStrokeWidth(dp * 1.5f);
        canvas.drawCircle(stick.baseX, stick.baseY, stick.radius, strokePaint);

        // Inner thumb cap
        float knobR = stick.radius * 0.44f;
        fillPaint.setColor(stick.pointerId != -1 ? 0xCC7CA7FF : 0x88394358);
        canvas.drawCircle(stick.knobX, stick.knobY, knobR, fillPaint);
        strokePaint.setColor(0xCCFFFFFF);
        strokePaint.setStrokeWidth(dp * 1.4f);
        canvas.drawCircle(stick.knobX, stick.knobY, knobR, strokePaint);

        textPaint.setColor(0xDDFFFFFF);
        textPaint.setTextSize(dp * 12f);
        canvas.drawText(tag, stick.knobX, stick.knobY + textPaint.getTextSize() * 0.36f, textPaint);
    }

    private void drawButton(Canvas canvas, ButtonHitbox b, float dp) {
        fillPaint.setColor(b.pressed ? ((b.accentColor & 0x00FFFFFF) | 0xBB000000) : 0x5C161A24);
        strokePaint.setColor(b.pressed ? 0xFFFFFFFF : ((b.accentColor & 0x00FFFFFF) | 0xAA000000));
        strokePaint.setStrokeWidth(dp * (b.pressed ? 2.2f : 1.5f));

        if (b.pill) {
            float rad = b.rect.height() * 0.5f;
            canvas.drawRoundRect(b.rect, rad, rad, fillPaint);
            canvas.drawRoundRect(b.rect, rad, rad, strokePaint);
        } else {
            float r = Math.min(b.rect.width(), b.rect.height()) * 0.5f;
            canvas.drawCircle(b.rect.centerX(), b.rect.centerY(), r, fillPaint);
            canvas.drawCircle(b.rect.centerX(), b.rect.centerY(), r, strokePaint);
        }

        // Draw crisp vector PlayStation face glyphs for △ ○ × □
        float cx = b.rect.centerX();
        float cy = b.rect.centerY();
        float symR = Math.min(b.rect.width(), b.rect.height()) * 0.24f;
        symbolPaint.setColor(b.pressed ? 0xFFFFFFFF : b.accentColor);
        symbolPaint.setStrokeWidth(dp * 2.3f);

        if ("△".equals(b.label)) {
            symbolPath.reset();
            symbolPath.moveTo(cx, cy - symR);
            symbolPath.lineTo(cx + symR * 0.95f, cy + symR * 0.82f);
            symbolPath.lineTo(cx - symR * 0.95f, cy + symR * 0.82f);
            symbolPath.close();
            canvas.drawPath(symbolPath, symbolPaint);
        } else if ("○".equals(b.label)) {
            canvas.drawCircle(cx, cy, symR * 0.92f, symbolPaint);
        } else if ("×".equals(b.label)) {
            float d = symR * 0.80f;
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, symbolPaint);
            canvas.drawLine(cx + d, cy - d, cx - d, cy + d, symbolPaint);
        } else if ("□".equals(b.label)) {
            float d = symR * 0.78f;
            canvas.drawRect(cx - d, cy - d, cx + d, cy + d, symbolPaint);
        } else {
            textPaint.setColor(b.pressed ? 0xFFFFFFFF : 0xE6FFFFFF);
            textPaint.setTextSize(dp * (b.pill ? 11.5f : 12f));
            canvas.drawText(b.label, cx, cy + textPaint.getTextSize() * 0.36f, textPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            requestUnbufferedDispatch(ev);
        }
        int action = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int pid = ev.getPointerId(idx);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                boolean hit = assignPointerDown(pid, x, y);
                if (!hit && action == MotionEvent.ACTION_DOWN) {
                    trackingCenterTap = true;
                    tapDownX = x;
                    tapDownY = y;
                    tapDownMs = System.currentTimeMillis();
                } else {
                    trackingCenterTap = false;
                }
                emitState(false);
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                int count = ev.getPointerCount();
                boolean moved = false;
                for (int i = 0; i < count; i++) {
                    int id = ev.getPointerId(i);
                    float x = ev.getX(i);
                    float y = ev.getY(i);
                    if (id == leftStick.pointerId) {
                        leftStick.update(x, y);
                        moved = true;
                    } else if (id == rightStick.pointerId) {
                        rightStick.update(x, y);
                        moved = true;
                    } else if (id == dpadPointerId) {
                        int nextMask = computeDpadMask(x, y);
                        if (nextMask != dpadMask) {
                            dpadMask = nextMask;
                            moved = true;
                        }
                    }
                }
                if (moved) {
                    emitState(false);
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                releasePointer(pid);
                if (action == MotionEvent.ACTION_UP && trackingCenterTap) {
                    trackingCenterTap = false;
                    float dx = ev.getX(idx) - tapDownX;
                    float dy = ev.getY(idx) - tapDownY;
                    float slop = density * 18f;
                    if (Math.hypot(dx, dy) < slop && (System.currentTimeMillis() - tapDownMs) < 350L) {
                        performClick();
                        if (listener != null) listener.onCenterTapOutsideControls();
                    }
                }
                emitState(false);
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                trackingCenterTap = false;
                resetAllInputs();
                return true;

            default:
                return super.onTouchEvent(ev);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private boolean assignPointerDown(int pid, float x, float y) {
        float slop = density * 8f;
        // 1. Buttons
        for (ButtonHitbox b : buttons) {
            if (x >= b.rect.left - slop && x <= b.rect.right + slop
                    && y >= b.rect.top - slop && y <= b.rect.bottom + slop) {
                b.pressed = true;
                activeButtonPointers.put(pid, b);
                return true;
            }
        }
        // 2. D-Pad
        if (dpadPointerId == -1
                && x >= dpadBounds.left - slop && x <= dpadBounds.right + slop
                && y >= dpadBounds.top - slop && y <= dpadBounds.bottom + slop) {
            dpadPointerId = pid;
            dpadMask = computeDpadMask(x, y);
            return true;
        }
        // 3. Left stick
        if (leftStick.pointerId == -1 && Math.hypot(x - leftStick.baseX, y - leftStick.baseY) <= leftStick.radius * 1.35f) {
            leftStick.pointerId = pid;
            leftStick.update(x, y);
            return true;
        }
        // 4. Right stick
        if (rightStick.pointerId == -1 && Math.hypot(x - rightStick.baseX, y - rightStick.baseY) <= rightStick.radius * 1.35f) {
            rightStick.pointerId = pid;
            rightStick.update(x, y);
            return true;
        }
        return false;
    }

    private void releasePointer(int pid) {
        ButtonHitbox b = activeButtonPointers.get(pid);
        if (b != null) {
            activeButtonPointers.remove(pid);
            // Only unpress if no other pointer holds the same button
            boolean stillHeld = false;
            for (int i = 0; i < activeButtonPointers.size(); i++) {
                if (activeButtonPointers.valueAt(i) == b) {
                    stillHeld = true;
                    break;
                }
            }
            if (!stillHeld) b.pressed = false;
        }
        if (pid == dpadPointerId) {
            dpadPointerId = -1;
            dpadMask = 0;
        }
        if (pid == leftStick.pointerId) {
            leftStick.reset();
        }
        if (pid == rightStick.pointerId) {
            rightStick.reset();
        }
    }

    private int computeDpadMask(float x, float y) {
        float dx = x - dpadBounds.centerX();
        float dy = y - dpadBounds.centerY();
        float dead = dpadBounds.width() * 0.12f;
        if (Math.hypot(dx, dy) < dead) return 0;
        int mask = 0;
        // Support cardinals + diagonals cleanly
        float ratio = 0.42f;
        if (dx < -dead && Math.abs(dx) >= Math.abs(dy) * ratio) mask |= ChiakiNative.BUTTON_DPAD_LEFT;
        if (dx > dead && Math.abs(dx) >= Math.abs(dy) * ratio) mask |= ChiakiNative.BUTTON_DPAD_RIGHT;
        if (dy < -dead && Math.abs(dy) >= Math.abs(dx) * ratio) mask |= ChiakiNative.BUTTON_DPAD_UP;
        if (dy > dead && Math.abs(dy) >= Math.abs(dx) * ratio) mask |= ChiakiNative.BUTTON_DPAD_DOWN;
        return mask;
    }

    private void emitState(boolean force) {
        int btnMask = dpadMask;
        int l2 = 0;
        int r2 = 0;
        for (ButtonHitbox b : buttons) {
            if (!b.pressed) continue;
            if (b.buttonBit == TRIGGER_L2_ID) {
                l2 = 255;
            } else if (b.buttonBit == TRIGGER_R2_ID) {
                r2 = 255;
            } else if (b.buttonBit > 0) {
                btnMask |= b.buttonBit;
            }
        }
        if (!force
                && btnMask == lastButtons && l2 == lastL2 && r2 == lastR2
                && leftStick.outX == lastLX && leftStick.outY == lastLY
                && rightStick.outX == lastRX && rightStick.outY == lastRY) {
            return;
        }
        lastButtons = btnMask;
        lastL2 = l2;
        lastR2 = r2;
        lastLX = leftStick.outX;
        lastLY = leftStick.outY;
        lastRX = rightStick.outX;
        lastRY = rightStick.outY;
        if (listener != null) {
            listener.onVirtualControllerStateChanged(btnMask, l2, r2, lastLX, lastLY, lastRX, lastRY);
        }
    }
}
