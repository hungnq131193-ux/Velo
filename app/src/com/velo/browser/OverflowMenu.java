package com.velo.browser;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Action ids and labels of the ⋮ menu. Since 1.1.2 the menu itself is the "Thẻ trang web" bottom sheet
 * ({@link SiteCardMenu}); {@code VeloBrowserActivity.handleOverflowAction} runs the actions.
 */
public final class OverflowMenu {

    public static final int ACTION_FORWARD = 1;
    public static final int ACTION_TOGGLE_BOOKMARK = 2;
    public static final int ACTION_DOWNLOADS = 3;
    public static final int ACTION_SITE_INFO = 4;
    public static final int ACTION_RELOAD_OR_STOP = 5;

    public static final int ACTION_NEW_TAB = 10;
    public static final int ACTION_NEW_INCOGNITO_TAB = 11;
    public static final int ACTION_HISTORY = 12;
    public static final int ACTION_BOOKMARKS = 13;
    public static final int ACTION_FIND_IN_PAGE = 14;
    public static final int ACTION_TOGGLE_DESKTOP = 15;
    public static final int ACTION_SHIELDS = 16;
    public static final int ACTION_SECURE_DNS = 17;
    public static final int ACTION_SETTINGS = 18;
    public static final int ACTION_TRANSLATE = 19;
    public static final int ACTION_TOGGLE_WEB_DARK = 20;
    public static final int ACTION_READER = 21;
    public static final int ACTION_MEDIA = 22;
    public static final int ACTION_ZAPPER = 23;
    public static final int ACTION_SAVE_PAGE = 24;
    /** 1.1.8: Gemini summary / questions about the page. */
    public static final int ACTION_GEMINI = 25;
    public static final int ACTION_READ_ALOUD = 26;
    public static final int ACTION_VIDEO_TOOLS = 27;
    public static final int ACTION_OPEN_IN_APP = 28;
    /** 1.2.3: Trợ lý Velo (voice assistant). */
    public static final int ACTION_ASSISTANT = 29;
    /** 1.3.0: share the page (site line of the sheet). */
    public static final int ACTION_SHARE = 30;
    /** 1.3.0: "Xoá dữ liệu duyệt web" sheet. */
    public static final int ACTION_CLEAR_DATA = 31;

    /** Quick row of the 1.1.2 menu sheet ({@link SiteCardMenu}), in order. */
    private static final List<String> QUICK_LABELS = Collections.unmodifiableList(Arrays.asList(
            "Tiến tới",
            "Tải lại",
            "Tìm",
            "Tải xuống",
            "Dịch"
    ));

    /** Per-site switches of the "Cho trang này" card (1.3.0: auto-translate = hold "Dịch"). */
    private static final List<String> SITE_TOGGLE_LABELS = Collections.unmodifiableList(Arrays.asList(
            "Chặn QC",
            "Bản PC",
            "Tối trang"
    ));

    /** Tool grid labels ({@link MenuTools}) plus the footer (Lá chắn · DNS · Cài đặt). */
    private static final List<String> ROW_LABELS = Collections.unmodifiableList(Arrays.asList(
            "Tab mới",
            "Tab ẩn danh",
            "Lịch sử",
            "Dấu trang",
            "Đọc gọn",
            "Đọc to trang",
            "Hỏi về trang",
            "Tải video",
            "Lưu ngoại tuyến",
            "Ẩn phần tử",
            "Âm thanh",
            "Trợ lý Velo",
            "Bản máy tính",
            "Làm tối trang web",
            "Lá chắn",
            "DNS",
            "Cài đặt"
    ));

    private OverflowMenu() {
    }

    public static List<String> quickActionLabels() {
        return QUICK_LABELS;
    }

    public static List<String> siteToggleLabels() {
        return SITE_TOGGLE_LABELS;
    }

    public static List<String> menuRowLabels() {
        return ROW_LABELS;
    }

    public static boolean shouldAnchorPopupUpward(int anchorScreenY, int screenHeightPx) {
        return screenHeightPx > 0 && anchorScreenY > (screenHeightPx / 2);
    }

    static String formatBadge(long n) {
        if (n <= 0) return null;
        if (n < 1000) return String.valueOf(n);
        if (n < 1000000) return (n / 1000) + "K";
        return (n / 1000000) + "M";
    }
}
