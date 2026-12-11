package com.netease.cloudmusic;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public class Velo107WarpTest {

    public static void main(String[] args) throws Exception {
        testWarpSpec();
        testDefaultBrowserManifest();
        System.out.println("ALL_VELO_107_WARP_TESTS_PASSED");
    }

    private static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), StandardCharsets.UTF_8);
    }

    private static void testWarpSpec() throws Exception {
        assert VeloMotionSpec.WARP_MS == 180 && VeloMotionSpec.SLIPSTREAM_MS >= 180 && VeloMotionSpec.SLIPSTREAM_MS <= 220;
        assert VeloMotionSpec.GLEAM_MS == 280;
        assert VeloMotionSpec.slipDirection(1, 3) == 1 && VeloMotionSpec.slipDirection(3, 1) == -1;
        assert VeloMotionSpec.breathPhase(0, 4500) == 0f;
        assert Math.abs(VeloMotionSpec.breathPhase(2250, 4500) - 1f) < 1e-4;
        assert VeloMotionSpec.breathPhase(4500, 4500) == 0f : "cycle wraps smoothly";
        assert VeloMotionSpec.breathPhase(10, 0) == 0f;
        float[] c = VeloMotionSpec.WARP_CURVE;
        assert c[0] == 0.05f && c[1] == 0.9f && c[2] == 0.1f && c[3] == 1.0f;
        String xml = read("app/res/interpolator/velo_emphasized.xml");
        assert xml.contains("controlX1=\"0.05\"") && xml.contains("controlY1=\"0.9\"")
                && xml.contains("controlX2=\"0.1\"") : "XML curve must match VeloMotionSpec.WARP_CURVE";
        String exit = read("app/res/anim/velo_screen_exit.xml");
        String popEnter = read("app/res/anim/velo_screen_pop_enter.xml");
        assert exit.contains("toXScale=\"0.96\"") && popEnter.contains("fromXScale=\"0.96\"");
    }

    private static void testDefaultBrowserManifest() throws Exception {
        String m = read("app/AndroidManifest.xml");
        assert m.contains("android.intent.category.APP_BROWSER");
        assert m.contains("android:mimeType=\"text/html\"");
        assert m.contains("android.intent.action.WEB_SEARCH");
        // the plain http/https VIEW filter without host is what makes the system offer Velo as browser
        int i = m.indexOf("<data android:scheme=\"https\"/>\n                <data android:scheme=\"http\"/>\n            </intent-filter>");
        assert i > 0 : "host-less http/https VIEW filter must stay";
    }
}
