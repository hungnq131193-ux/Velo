package com.netease.cloudmusic;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

public class VeloDonateTest {

    public static void main(String[] args) throws Exception {
        testPayload();
        testMatrix();
        testSettingsEntry();
        System.out.println("ALL_VELO_DONATE_TESTS_PASSED");
    }

    private static int crc16(String s) {
        int crc = 0xFFFF;
        for (int i = 0; i < s.length(); i++) {
            crc ^= (s.charAt(i) & 0xFF) << 8;
            for (int b = 0; b < 8; b++) {
                crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x1021) & 0xFFFF : (crc << 1) & 0xFFFF;
            }
        }
        return crc;
    }

    private static void testPayload() {
        String p = VeloDonate.VIETQR_PAYLOAD;
        assert p.startsWith("000201") && p.contains("A000000727") && p.contains("970422") : "Napas VietQR for MBBank";
        String body = p.substring(0, p.length() - 4);
        assert body.endsWith("6304");
        assert String.format("%04X", crc16(body)).equals(p.substring(p.length() - 4)) : "EMV CRC must match";
        assert VeloDonate.groupedAccount().equals("8998 8889 993");
    }

    private static void testMatrix() {
        int[][] eyes = {{0, 0}, {0, 34}, {34, 0}};
        for (int[] e : eyes) {
            for (int i = 0; i < 7; i++) {
                assert VeloDonate.isDark(e[0], e[1] + i) && VeloDonate.isDark(e[0] + 6, e[1] + i);
                assert VeloDonate.isDark(e[0] + i, e[1]) && VeloDonate.isDark(e[0] + i, e[1] + 6);
            }
            assert !VeloDonate.isDark(e[0] + 1, e[1] + 1) && VeloDonate.isDark(e[0] + 3, e[1] + 3);
        }
        assert !VeloDonate.isDark(-1, 0) && !VeloDonate.isDark(0, 41);
        for (int i = 8; i < 33; i++) {
            assert VeloDonate.isDark(6, i) == (i % 2 == 0) : "timing pattern row";
            assert VeloDonate.isDark(i, 6) == (i % 2 == 0) : "timing pattern column";
        }
    }

    private static void testSettingsEntry() throws Exception {
        String ntp = new String(Files.readAllBytes(Paths.get(
                "app/src/com/netease/cloudmusic/NewTabPageView.java")), StandardCharsets.UTF_8);
        int donate = ntp.indexOf("topAccountRow.addView(buildDonateChip(ctx, dark));");
        int google = ntp.indexOf("topAccountRow.addView(gChip);");
        assert donate > 0 && google == donate + "topAccountRow.addView(buildDonateChip(ctx, dark));".length() + 9
                : "donate chip sits right next to the Google chip on the home page";
        String settings = new String(Files.readAllBytes(Paths.get(
                "app/src/com/netease/cloudmusic/VeloSettingsActivity.java")), StandardCharsets.UTF_8);
        assert !settings.contains("VeloDonate") : "no donate entry in Settings";
    }
}
