package com.netease.cloudmusic;

public class VideoOrientationAndMathTest {
    public static void main(String[] args) {
        assert VideoFitMath.initialOrientation() == 6;
        assert VideoFitMath.orientationForVideoSize(1920, 1080, false, 6) == 6;
        assert VideoFitMath.orientationForVideoSize(1080, 1920, false, 6) == 1;
        assert VideoFitMath.orientationForVideoSize(1080, 1920, true, 6) == 6;
        int[] fit = VideoFitMath.computeVideoSize(2400, 1080, 1920, 1080, VideoFitMath.MODE_FIT);
        assert fit[0] == 1920 && fit[1] == 1080;
        int[] fill = VideoFitMath.computeVideoSize(2400, 1080, 1920, 1080, VideoFitMath.MODE_FILL);
        assert fill[0] == 2400 && fill[1] == 1350;
        assert "ACTION_VELO_PIP_PLAY_PAUSE".equals(VeloVideoBridge.ACTION_PIP_PLAY_PAUSE);
        assert "ACTION_VELO_PIP_REWIND".equals(VeloVideoBridge.ACTION_PIP_REWIND);
        assert "ACTION_VELO_PIP_FORWARD".equals(VeloVideoBridge.ACTION_PIP_FORWARD);
        System.out.println("VIDEO_ORIENTATION_AND_MATH_TEST_PASSED");
    }
}
