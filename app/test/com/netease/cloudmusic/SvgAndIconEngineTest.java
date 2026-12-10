package com.netease.cloudmusic;

import java.util.List;
import java.util.Map;

public class SvgAndIconEngineTest {
    public static void main(String[] args) {
        // 1. Standard & compact-flag elliptical arcs (A/a) must emit cubic Beziers ('C') and reach exact endpoint
        List<SvgPathParser.Cmd> home = SvgPathParser.parse(
                "M4.2 10.3L12 4l7.8 6.3V19a1.2 1.2 0 0 1-1.2 1.2h-4.2v-5.6H9.6v5.6H5.4A1.2 1.2 0 0 1 4.2 19z");
        boolean hasCubic = false;
        for (SvgPathParser.Cmd c : home) {
            if (c.type == 'C') {
                hasCubic = true;
            }
            for (float v : c.args) {
                assert !Float.isNaN(v) && !Float.isInfinite(v) : "Non-finite coord in HOME";
            }
        }
        assert hasCubic : "Arc command A/a in HOME must convert to cubic Bezier segments";

        // Compact flags '01' / '10' without spaces
        List<SvgPathParser.Cmd> compact = SvgPathParser.parse("M10 10a5 5 0 01-5 5 5 5 0 105-5z");
        int cubics = 0;
        float endX = 0f, endY = 0f;
        for (SvgPathParser.Cmd c : compact) {
            if (c.type == 'C') {
                cubics++;
                endX = c.args[4];
                endY = c.args[5];
            }
        }
        assert cubics >= 2 : "Expected >= 2 cubic segments for two compact arcs, got " + cubics;
        assert Math.abs(endX - 10f) < 0.02f && Math.abs(endY - 10f) < 0.02f
                : "Second compact arc must close back to (10,10), got (" + endX + "," + endY + ")";

        // Degenerate zero-radius arc must fall back to line segment without NaN
        List<SvgPathParser.Cmd> zeroR = SvgPathParser.parse("M2 2A0 5 0 0 1 8 9");
        assert zeroR.size() == 2 && zeroR.get(1).type == 'L'
                && Math.abs(zeroR.get(1).args[0] - 8f) < 0.01f
                && Math.abs(zeroR.get(1).args[1] - 9f) < 0.01f;

        // Smooth quadratic T/t
        List<SvgPathParser.Cmd> smoothQ = SvgPathParser.parse("M2 12Q7 2 12 12t10 0");
        assert smoothQ.size() == 3 && smoothQ.get(2).type == 'Q'
                && Math.abs(smoothQ.get(2).args[0] - 17f) < 0.01f
                && Math.abs(smoothQ.get(2).args[2] - 22f) < 0.01f;

        // Every single icon in VeloIcons must parse with >= 2 drawing commands and finite coords
        Map<String, String> all = VeloIcons.allPathsForTest();
        assert all.size() >= 34 : "Expected >= 34 browser & video icons, got " + all.size();
        for (Map.Entry<String, String> e : all.entrySet()) {
            List<SvgPathParser.Cmd> cmds = SvgPathParser.parse(e.getValue());
            assert cmds.size() >= 2 : "Icon " + e.getKey() + " produced too few commands: " + cmds.size();
            for (SvgPathParser.Cmd c : cmds) {
                for (float v : c.args) {
                    assert Float.isFinite(v) && v >= -8f && v <= 32f
                            : "Out-of-bounds coord " + v + " in icon " + e.getKey();
                }
            }
        }

        // VeloIcons.chipSpecForTest verifies chipColor is preserved and 2 layers are produced
        int[] chipSpec = VeloIcons.chipSpecForTest(0xFFD3E3FD, 0xFF0B57D0);
        assert chipSpec.length == 2 && chipSpec[0] == 0xFFD3E3FD && chipSpec[1] == 0xFF0B57D0;

        System.out.println("SVG_AND_ICON_ENGINE_TEST_PASSED (" + all.size() + " icons)");
    }
}
