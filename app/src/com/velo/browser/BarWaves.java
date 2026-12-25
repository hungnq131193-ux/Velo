package com.velo.browser;

import android.os.SystemClock;
import android.view.View;

/**
 * The slow waves in the liquid look: inside the glass of the toolbar (1.3.7) and, gentler, in every
 * other picture and the glass on it (1.3.8, {@link VeloGlass.Backdrop#calm}). Only while the glass is in front
 * and in use: the waves come to rest {@link #REST_MS} after the last touch or scroll and never run with motion
 * reduced or off.
 */
final class BarWaves implements Runnable {

    /** What moves: {@code phase} in seconds. */
    interface Water {
        void flow(float phase);
    }

    /** Where the glass stands. */
    interface Stage {
        /** False: nobody looks (another app or screen in front, sheet closed): stop at once. */
        boolean inFront();

        /** True: wait for now (bars hidden, or a page is being scrolled and gets every frame). */
        boolean hold();
    }

    static final long REST_MS = 20_000L;
    static final long FRAME_MS = 33L;
    /** The gentle waves move less than a pixel a frame at this rate: smooth, and lighter on the battery. */
    static final long CALM_FRAME_MS = 50L;
    private static final float EASE_S = 0.9f;

    private final View host;
    private final Water[] waters;
    private final long frameMs;
    private final Stage stage;
    private long activeUntil;
    private long last;
    private boolean running;
    private float speed;
    private float phase;

    /** {@code waters} is read each frame: its entries may be replaced. */
    BarWaves(View host, Water[] waters, long frameMs, Stage stage) {
        this.host = host;
        this.waters = waters;
        this.frameMs = frameMs;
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
            host.postDelayed(this, frameMs);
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
            for (Water w : waters) {
                if (w != null) {
                    w.flow(phase);
                }
            }
        }
        host.postDelayed(this, frameMs);
    }
}
