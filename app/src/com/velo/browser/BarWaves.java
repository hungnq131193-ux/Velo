package com.velo.browser;

import android.os.SystemClock;
import android.view.View;

/**
 * The slow waves inside the glass of the toolbar and of the menu sheet (1.3.7, liquid look only): the picture behind
 * the buttons drifts and bends, the surface around them stays flat. About 30 frames a second, only while the glass is
 * in front and in use: the waves come to rest {@link #REST_MS} after the last touch and never run with motion reduced
 * or off.
 */
final class BarWaves implements Runnable {

    /** Where the glass stands. */
    interface Stage {
        /** False: nobody looks (another app or screen in front, sheet closed): stop at once. */
        boolean inFront();

        /** True: wait for now (bars hidden, or a page is being scrolled and gets every frame). */
        boolean hold();
    }

    static final long REST_MS = 20_000L;
    private static final long FRAME_MS = 33L;
    private static final float EASE_S = 0.9f;

    private final View host;
    private final VeloGlass.Backdrop[] bars;
    private final Stage stage;
    private long activeUntil;
    private long last;
    private boolean running;
    private float speed;
    private float phase;

    BarWaves(View host, VeloGlass.Backdrop[] bars, Stage stage) {
        this.host = host;
        this.bars = bars;
        this.stage = stage;
    }

    /** Pure rule (unit-tested): 0..1, eases towards moving or resting by {@code dt} seconds. */
    static float ease(float speed, boolean moving, float dt) {
        float s = speed + (moving ? dt : -dt) / EASE_S;
        return Math.max(0f, Math.min(1f, s));
    }

    /** A touch, a return to Velo, a restyled bar or an opened sheet. */
    void wake() {
        activeUntil = SystemClock.uptimeMillis() + REST_MS;
        if (!running && VeloGlass.on(host.getContext()) && VeloMotion.spatial(host.getContext())) {
            running = true;
            last = SystemClock.uptimeMillis();
            host.postDelayed(this, FRAME_MS);
        }
    }

    @Override
    public void run() {
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.1f, (now - last) / 1000f);
        last = now;
        boolean inFront = stage.inFront();
        speed = ease(speed, inFront && now < activeUntil, dt);
        if (!inFront || speed <= 0f && now >= activeUntil) {
            running = false;
            speed = 0f;
            return;
        }
        if (!stage.hold()) {
            phase += dt * speed;
            for (VeloGlass.Backdrop b : bars) {
                if (b != null) {
                    b.flow(phase);
                }
            }
        }
        host.postDelayed(this, FRAME_MS);
    }
}
