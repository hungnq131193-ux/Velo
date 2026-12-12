package com.netease.cloudmusic;

import java.util.List;

public class UiContractTest {
    public static void main(String[] args) {
        // 1.1.2 menu sheet: quick row order and the labels shown
        List<String> quick = OverflowMenu.quickActionLabels();
        assert quick.size() == 4
                && "Tiến tới".equals(quick.get(0))
                && "Tải lại".equals(quick.get(1))
                && "Tìm trong trang".equals(quick.get(2))
                && "Tải xuống".equals(quick.get(3));

        List<String> rows = OverflowMenu.menuRowLabels();
        assert rows.contains("Tab mới")
                && rows.contains("Tab ẩn danh")
                && rows.contains("Lịch sử")
                && rows.contains("Dấu trang")
                && rows.contains("Trang web cho máy tính")
                && rows.contains("Chặn quảng cáo")
                && rows.contains("DNS bảo mật")
                && rows.contains("Cài đặt");
        assert OverflowMenu.siteToggleLabels().size() == 4;

        // Verify theme palette avoids legacy beige/serif AI tokens
        assert rows.contains("Làm tối trang web") && OverflowMenu.siteToggleLabels().contains("Tự dịch");
        assert VeloTheme.LIGHT_BG == 0xFFFFFFFF : "Light toolbar/page must be pure #FFFFFF";
        assert VeloTheme.LIGHT_OMNIBOX != VeloTheme.LIGHT_BG : "Omnibox pill must stand out from the toolbar";
        assert VeloTheme.DARK_BG == 0xFF121317 : "1.0.9 dark bg";
        assert VeloTheme.INCOGNITO_BG == 0xFF16141B : "1.0.9 incognito bg";
        System.out.println("UI_CONTRACT_TEST_PASSED");
    }
}
