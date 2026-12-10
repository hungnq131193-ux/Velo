package com.netease.cloudmusic;

/**
 * Orientation state machine & Fit/Fill/Stretch aspect-ratio layout math for Cinema Player.
 */
public final class VideoFitMath {

    public static final int ORIENTATION_LANDSCAPE = 0;
    public static final int ORIENTATION_PORTRAIT = 1;
    public static final int ORIENTATION_SENSOR_LANDSCAPE = 6;

    public static final int MODE_FIT = 0;
    public static final int MODE_FILL = 1;
    public static final int MODE_STRETCH = 2;

    private VideoFitMath() {
    }

    public static int initialOrientation() {
        return ORIENTATION_SENSOR_LANDSCAPE;
    }

    public static int orientationForVideoSize(int videoW, int videoH, boolean userOverridden, int currentRequested) {
        if (userOverridden || videoW <= 0 || videoH <= 0) {
            return currentRequested;
        }
        return (videoH > videoW) ? ORIENTATION_PORTRAIT : ORIENTATION_SENSOR_LANDSCAPE;
    }

    public static int toggledOrientation(int configOrientation, int containerW, int containerH) {
        boolean isLandscape;
        if (containerW > 0 && containerH > 0 && containerW != containerH) {
            isLandscape = containerW > containerH;
        } else {
            isLandscape = (configOrientation == 2);
        }
        return isLandscape ? ORIENTATION_PORTRAIT : ORIENTATION_SENSOR_LANDSCAPE;
    }

    public static int[] computeVideoSize(int containerW, int containerH, int videoW, int videoH, int mode) {
        if (containerW <= 0 || containerH <= 0) {
            return new int[]{Math.max(1, containerW), Math.max(1, containerH)};
        }
        if (videoW <= 0 || videoH <= 0 || mode == MODE_STRETCH) {
            return new int[]{containerW, containerH};
        }
        float cRatio = (float) containerW / (float) containerH;
        float vRatio = (float) videoW / (float) videoH;
        int outW, outH;
        if (mode == MODE_FILL) {
            if (vRatio > cRatio) {
                outH = containerH;
                outW = Math.round(containerH * vRatio);
            } else {
                outW = containerW;
                outH = Math.round(containerW / vRatio);
            }
        } else {
            if (vRatio > cRatio) {
                outW = containerW;
                outH = Math.round(containerW / vRatio);
            } else {
                outH = containerH;
                outW = Math.round(containerH * vRatio);
            }
        }
        return new int[]{Math.max(1, outW), Math.max(1, outH)};
    }
}
