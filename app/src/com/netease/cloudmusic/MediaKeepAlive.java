package com.netease.cloudmusic;

/**
 * 1.1.2 background playback policy (pure, unit tested). A short pause (next video autoplay, ad break,
 * buffering, track change) keeps the media service in the foreground with its locks for
 * {@link #PAUSE_GRACE_MS}: dropping out at once let Android freeze the app with the screen off, so the
 * next video never started.
 */
final class MediaKeepAlive {

    static final long PAUSE_GRACE_MS = 90_000L;

    private MediaKeepAlive() {
    }

    /** {@code lastPlayingAt} / {@code now}: elapsedRealtime millis; 0 = never played. */
    static boolean inPauseGrace(long lastPlayingAt, long now) {
        return lastPlayingAt > 0L && now >= lastPlayingAt && now - lastPlayingAt < PAUSE_GRACE_MS;
    }
}
