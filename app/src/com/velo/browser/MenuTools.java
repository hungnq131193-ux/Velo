package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 1.3.0: the tool grid of the ⋮ sheet. Each tool has a stable key, an icon, a label and a group colour;
 * the user can reorder and hide tools ("Sắp xếp"). The order / hidden lists are saved as comma lists.
 */
final class MenuTools {

    static final String PREFS = "velo_menu_tools";
    static final String KEY_ORDER = "order";
    static final String KEY_HIDDEN = "hidden";

    static final String NEW_TAB = "new_tab";
    static final String INCOGNITO = "incognito";
    static final String HISTORY = "history";
    static final String CLEAR_DATA = "clear_data";
    static final String BOOKMARKS = "bookmarks";
    static final String READER = "reader";
    static final String READ_ALOUD = "read_aloud";
    static final String ASK = "ask";
    static final String VIDEO = "video";
    static final String SAVE = "save";
    static final String ZAPPER = "zapper";
    static final String MEDIA = "media";
    static final String ASSISTANT = "assistant";
    static final String OPEN_APP = "open_app";
    static final String DESKTOP = "desktop";
    static final String WEB_DARK = "web_dark";

    /** Default order (also the order new tools are appended in). */
    static final List<String> DEFAULT_ORDER = Collections.unmodifiableList(Arrays.asList(
            NEW_TAB, INCOGNITO, HISTORY, BOOKMARKS,
            READER, READ_ALOUD, ASK, VIDEO,
            SAVE, ZAPPER, MEDIA, ASSISTANT,
            OPEN_APP, DESKTOP, WEB_DARK, CLEAR_DATA));

    /** Group colours (icon colour; the tile is the same colour, faint). */
    static final int BLUE = 0xFF5B8CFF;
    static final int VIOLET = 0xFFA78BFA;
    static final int AMBER = 0xFFF2A93B;
    static final int PINK = 0xFFEC6BAE;
    static final int TEAL = 0xFF22C3A6;
    static final int GREEN = 0xFF3FBF6F;
    static final int INDIGO = 0xFF7C83F5;
    static final int RED = 0xFFF0605D;
    static final int SKY = 0xFF38A8E8;
    static final int ORANGE = 0xFFF08A3C;
    static final int CYAN = 0xFF1FB8CF;
    static final int SLATE = 0xFF8A93A6;

    private MenuTools() {
    }

    static int color(String key) {
        switch (key) {
            case NEW_TAB:
                return BLUE;
            case INCOGNITO:
                return VIOLET;
            case HISTORY:
                return AMBER;
            case BOOKMARKS:
                return PINK;
            case READER:
                return TEAL;
            case READ_ALOUD:
                return GREEN;
            case ASK:
            case ASSISTANT:
                return INDIGO;
            case VIDEO:
                return RED;
            case SAVE:
                return SKY;
            case ZAPPER:
                return ORANGE;
            case MEDIA:
                return CYAN;
            case DESKTOP:
                return SKY;
            case WEB_DARK:
                return VIOLET;
            case CLEAR_DATA:
                return RED;
            default:
                return SLATE;
        }
    }

    static String icon(String key, boolean incognito) {
        switch (key) {
            case NEW_TAB:
                return incognito ? VeloIcons.TABS : VeloIcons.PLUS;
            case INCOGNITO:
                return VeloIcons.INCOGNITO;
            case HISTORY:
                return VeloIcons.CLOCK;
            case BOOKMARKS:
                return VeloIcons.BOOKMARK;
            case READER:
                return VeloIcons.BOOK;
            case READ_ALOUD:
                return VeloIcons.READ_ALOUD;
            case ASK:
                return VeloIcons.SPARK;
            case VIDEO:
                return VeloIcons.VIDEO;
            case SAVE:
                return VeloIcons.PAGE;
            case ZAPPER:
                return VeloIcons.TARGET;
            case MEDIA:
                return VeloIcons.EQ;
            case ASSISTANT:
                return VeloIcons.ASSISTANT;
            case OPEN_APP:
                return VeloIcons.EXTERNAL;
            case DESKTOP:
                return VeloIcons.MONITOR;
            case WEB_DARK:
                return VeloIcons.MOON;
            case CLEAR_DATA:
                return VeloIcons.DELETE;
            default:
                return VeloIcons.INFO;
        }
    }

    /** Label; {@code appName} only for {@link #OPEN_APP}. */
    static String label(String key, boolean incognito, String appName) {
        switch (key) {
            case NEW_TAB:
                return incognito ? "Tab thường" : "Tab mới";
            case INCOGNITO:
                return incognito ? "Tab ẩn danh mới" : "Tab ẩn danh";
            case HISTORY:
                return "Lịch sử";
            case BOOKMARKS:
                return "Dấu trang";
            case READER:
                return "Đọc gọn";
            case READ_ALOUD:
                return "Đọc to trang";
            case ASK:
                return "Hỏi về trang";
            case VIDEO:
                return "Tải video";
            case SAVE:
                return "Lưu ngoại tuyến";
            case ZAPPER:
                return "Ẩn phần tử";
            case MEDIA:
                return "Âm thanh";
            case ASSISTANT:
                return "Trợ lý Velo";
            case OPEN_APP:
                return appName != null ? "Mở trong " + appName : "Mở trong ứng dụng";
            case DESKTOP:
                return "Bản máy tính";
            case WEB_DARK:
                return "Làm tối trang web";
            case CLEAR_DATA:
                return "Xoá dữ liệu";
            default:
                return key;
        }
    }

    static int action(String key) {
        switch (key) {
            case NEW_TAB:
                return OverflowMenu.ACTION_NEW_TAB;
            case INCOGNITO:
                return OverflowMenu.ACTION_NEW_INCOGNITO_TAB;
            case HISTORY:
                return OverflowMenu.ACTION_HISTORY;
            case BOOKMARKS:
                return OverflowMenu.ACTION_BOOKMARKS;
            case READER:
                return OverflowMenu.ACTION_READER;
            case READ_ALOUD:
                return OverflowMenu.ACTION_READ_ALOUD;
            case ASK:
                return OverflowMenu.ACTION_GEMINI;
            case VIDEO:
                return OverflowMenu.ACTION_VIDEO_TOOLS;
            case SAVE:
                return OverflowMenu.ACTION_SAVE_PAGE;
            case ZAPPER:
                return OverflowMenu.ACTION_ZAPPER;
            case MEDIA:
                return OverflowMenu.ACTION_MEDIA;
            case ASSISTANT:
                return OverflowMenu.ACTION_ASSISTANT;
            case OPEN_APP:
                return OverflowMenu.ACTION_OPEN_IN_APP;
            case DESKTOP:
                return OverflowMenu.ACTION_TOGGLE_DESKTOP;
            case WEB_DARK:
                return OverflowMenu.ACTION_TOGGLE_WEB_DARK;
            case CLEAR_DATA:
                return OverflowMenu.ACTION_CLEAR_DATA;
            default:
                return 0;
        }
    }

    /**
     * Whether the tool makes sense right now. Page tools need a web page; the New Tab page instead gets
     * the global desktop / dark tiles (its site card is not shown).
     */
    static boolean available(String key, boolean onWebPage, boolean incognito, boolean hasApp) {
        switch (key) {
            case READER:
            case READ_ALOUD:
            case VIDEO:
            case ZAPPER:
                return onWebPage;
            case ASK:
                return onWebPage && !incognito;
            case ASSISTANT:
            case CLEAR_DATA:
                return !incognito;
            case OPEN_APP:
                return onWebPage && hasApp;
            case DESKTOP:
            case WEB_DARK:
                return !onWebPage;
            default:
                return true;
        }
    }

    /**
     * The saved order cleaned up: unknown keys dropped, duplicates removed, tools missing from the
     * saved list (new in an update) put back at their default place.
     */
    static List<String> mergeOrder(String saved) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (saved != null) {
            for (String k : saved.split(",")) {
                k = k.trim();
                if (DEFAULT_ORDER.contains(k) && seen.add(k)) {
                    out.add(k);
                }
            }
        }
        for (int i = 0; i < DEFAULT_ORDER.size(); i++) {
            String k = DEFAULT_ORDER.get(i);
            if (seen.add(k)) {
                // right after its default neighbour, wherever the user put that one
                int at = i == 0 ? 0 : out.indexOf(DEFAULT_ORDER.get(i - 1)) + 1;
                out.add(at, k);
            }
        }
        return out;
    }

    static Set<String> parseHidden(String saved) {
        Set<String> out = new LinkedHashSet<>();
        if (saved != null) {
            for (String k : saved.split(",")) {
                k = k.trim();
                if (DEFAULT_ORDER.contains(k)) {
                    out.add(k);
                }
            }
        }
        return out;
    }

    /** Moves {@code from} to {@code to} (list indices); returns the same list. */
    static List<String> move(List<String> order, int from, int to) {
        if (from < 0 || from >= order.size() || to < 0 || to >= order.size() || from == to) {
            return order;
        }
        String k = order.remove(from);
        order.add(to, k);
        return order;
    }

    static String join(Iterable<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(k);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ storage

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static List<String> order(Context ctx) {
        return mergeOrder(prefs(ctx).getString(KEY_ORDER, null));
    }

    static Set<String> hidden(Context ctx) {
        return parseHidden(prefs(ctx).getString(KEY_HIDDEN, null));
    }

    static void save(Context ctx, List<String> order, Set<String> hidden) {
        prefs(ctx).edit().putString(KEY_ORDER, join(order)).putString(KEY_HIDDEN, join(hidden)).apply();
    }

    static void reset(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }
}
