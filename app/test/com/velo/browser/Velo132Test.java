package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.3.2 TDD suite:
 * 1. Option 1 (Banking RASP / LPBank Plus / Play Protect compatibility):
 *    - Complete removal of BIND_ACCESSIBILITY_SERVICE and VeloAssistantHands.
 *    - Direct chat deep-link & phone normalization in VeloAssistantPhone (WhatsApp, Telegram, Viber, Zalo)
 *      with strict exact recipient matching ("Lan" never picks "Lan Anh") and ACTION_SEND fallback.
 * 2. Scroll, touch & drag smoothness (zero jank):
 *    - VeloPlayerGuard passive touch/pointer listeners (restores Chromium GPU compositor fast-scroll),
 *      pointerdown/touchstart deduplication, and zero-media fast exit before elementsFromPoint.
 *    - BARS_SCROLL_JS skips main-document __veloBars.s JNI duplication, ignores <pre>/<code> small scrollers,
 *      and caches scrollHeight across frames.
 *    - BarsAutoHider avoids per-pixel scheduleSettle() churn and pre-arms pageSettled() on tab switch / commit.
 *    - VeloSheet avoids full-screen hardware FBO layer on android.R.id.content and resets drag downY on intercept.
 *    - FullscreenVideoLayer zero-allocation TileDrawable for storyboard scrubbing; rAF-throttled posBar.
 * 3. Display & contrast bugs across narrow phones, dark/incognito, edge-to-edge & landscape rotation:
 *    - TabSwitcherView single-line compact header on <=360dp phones; SiteCardMenu badge unclipped & dynamic rotation height;
 *      VeloPageReader incognito chip contrast, dark play icon contrast, and dynamic bottom margin;
 *      VeloSheet & CapsuleBar.MediaDeck dark accent contrast; VeloSheets nav-bar inset & dynamic max height;
 *      VeloAssistantActivity landscape/IME header safety & unclipped voice Orb; FullscreenVideoLayer edge-to-edge scrims;
 *      Incognito reader dark theme, PlusMenu left-hand pivot, API 28-29 landscape cutout insets.
 * 4. Deep battery optimization:
 *    - Release FLAG_KEEP_SCREEN_ON when fullscreen/cinema video pauses or ends.
 *    - Freeze WebViews & stop FullscreenVideoLayer.poll when paused fullscreen app goes to background.
 *    - Event-driven VOLUME_CHANGED_ACTION in VeloAudioDsp (eliminates 1.8s continuous ADAPT_POLL Binder wakeup).
 *    - 20s IDLE_REST_MS & focus gating for SettingsMirror and VeloAssistantFx.Orb; stop NewTabPageView warpWatch in background.
 */
public class Velo132Test {

    public static void main(String[] args) throws Exception {
        testZeroAccessibilityAndDirectChatDeepLinks();
        testPassiveTouchAndScrollJankElimination();
        testUiDisplayAndContrastFixes();
        testDeepBatteryOptimizations();
        System.out.println("Velo132Test OK");
    }

    static String read(String relPath) throws Exception {
        File f = new File(relPath);
        if (!f.exists()) {
            f = new File("/opt/openclaw/velo-cloudmusic/" + relPath);
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String src(String javaFile) throws Exception {
        return read("app/src/com/velo/browser/" + javaFile);
    }

    static void testZeroAccessibilityAndDirectChatDeepLinks() throws Exception {
        String man = read("app/AndroidManifest.xml");
        assert !man.contains("BIND_ACCESSIBILITY_SERVICE") : "Manifest must never declare BIND_ACCESSIBILITY_SERVICE";
        assert !man.contains("VeloAssistantHands") : "VeloAssistantHands service must be removed from Manifest";
        assert !man.contains("velo_assistant_hands") : "velo_assistant_hands metadata must be removed";

        assert !new File("app/src/com/velo/browser/VeloAssistantHands.java").exists()
                && !new File("/opt/openclaw/velo-cloudmusic/app/src/com/velo/browser/VeloAssistantHands.java").exists()
                : "VeloAssistantHands.java must be deleted";
        assert !new File("app/res/xml/velo_assistant_hands.xml").exists()
                && !new File("/opt/openclaw/velo-cloudmusic/app/res/xml/velo_assistant_hands.xml").exists()
                : "velo_assistant_hands.xml must be deleted";

        String act = src("VeloAssistantActivity.java");
        assert !act.contains("ACTION_ACCESSIBILITY_SETTINGS") && !act.contains("Velo tự bấm gửi")
                : "Assistant must never prompt for Accessibility settings";

        // Exact recipient name safety preserved in VeloAssistantPhone
        assert VeloAssistantPhone.matchesRecipient("Lan", "Lan");
        assert VeloAssistantPhone.matchesRecipient("lan", "LAN");
        assert !VeloAssistantPhone.matchesRecipient("Lan", "Lan Anh") : "never match a longer name";
        assert !VeloAssistantPhone.matchesRecipient("Lan", "Lan (sếp)");
        assert VeloAssistantPhone.matchesRecipient("nhóm Honor Việt Nam", "Honor Việt Nam");
        assert !VeloAssistantPhone.matchesRecipient("a", "a");

        // Phone normalization & direct chat URI construction without Accessibility
        assert "84912345678".equals(VeloAssistantPhone.toE164Digits("0912 345 678"));
        assert "84912345678".equals(VeloAssistantPhone.toE164Digits("+84-912-345-678"));
        assert "84912345678".equals(VeloAssistantPhone.toE164Digits("84912345678"));
        assert "14155550100".equals(VeloAssistantPhone.toE164Digits("+1 (415) 555-0100"));
        assert VeloAssistantPhone.toE164Digits("12345") == null;

        assert "0912345678".equals(VeloAssistantPhone.toZaloPhoneDigits("+84 912 345 678"));
        assert "0912345678".equals(VeloAssistantPhone.toZaloPhoneDigits("0912-345-678"));
        assert "14155550100".equals(VeloAssistantPhone.toZaloPhoneDigits("+1 415 555 0100"));

        String wa = VeloAssistantPhone.buildDirectChatUri("whatsapp", "Hùng", "0912 345 678", "Alo anh");
        assert wa != null && wa.startsWith("whatsapp://send?phone=84912345678&text=") && wa.contains("Alo");

        String tgPhone = VeloAssistantPhone.buildDirectChatUri("telegram", "Hùng", "+84912345678", "Xin chào");
        assert tgPhone != null && tgPhone.startsWith("tg://resolve?phone=84912345678&text=");

        String tgUser = VeloAssistantPhone.buildDirectChatUri("telegram", "@hungnq131193", null, "Báo cáo");
        assert tgUser != null && tgUser.startsWith("tg://resolve?domain=hungnq131193&text=");

        String vb = VeloAssistantPhone.buildDirectChatUri("viber", "Hùng", "0912345678", "Tối gặp");
        assert "viber://chat?number=%2B84912345678".equals(vb) : vb;

        String zl = VeloAssistantPhone.buildDirectChatUri("zalo", "Hùng", "+84 912 345 678", "Mai họp");
        assert "https://zalo.me/0912345678".equals(zl) : zl;

        // Groups or Messenger without phone -> null so caller uses native ACTION_SEND share sheet
        assert VeloAssistantPhone.buildDirectChatUri("messenger", "Lan", "0912345678", "Hi") == null;
        assert VeloAssistantPhone.buildDirectChatUri("zalo", "nhóm gia đình", null, "Hi") == null;
    }

    static void testPassiveTouchAndScrollJankElimination() throws Exception {
        // 1. VeloPlayerGuard must NOT block Chromium GPU compositor touch scrolling with passive:false on touchstart/touchend
        String pg = VeloPlayerGuard.TOP_JS;
        assert pg.contains("passive:true") : "touch/pointer listeners must be passive:true for compositor fast-scroll";
        assert !pg.contains("D=['pointerdown','touchstart','mousedown'],L=['pointerup','touchend','mouseup','click','auxclick'];"
                + "for(var i=0;i<D.length;i++)window.addEventListener(D[i],down,{capture:true,passive:false})")
                : "touchstart/pointerdown must never be registered with passive:false";
        assert pg.contains("getElementsByTagName('video')") && pg.contains("getElementsByTagName('iframe')")
                : "text-only pages fast-exit before synchronous elementsFromPoint layout hit-test";

        // 2. BARS_SCROLL_JS must not duplicate main-document scroll via JNI or hide bars on small <pre>/<code> boxes
        String act = src("VeloBrowserActivity.java");
        assert VeloBrowserActivity.BARS_SCROLL_JS.contains("k!==document.documentElement")
                && VeloBrowserActivity.BARS_SCROLL_JS.contains("clientWidth")
                : "BARS_SCROLL_JS only sends __veloBars.s for large inner scrollers, never main document or tiny code blocks";

        // 3. BarsAutoHider avoids per-pixel scheduleSettle() churn
        String hider = src("BarsAutoHider.java");
        String onScroll = Velo125BarsTest.between(hider, "    void onPageScrolled(int y, int oldY) {",
                "    /** Scroll inside an element");
        assert !onScroll.contains("scheduleSettle()") : "onPageScrolled must not hammer MessageQueue on every scroll pixel";

        // 4. VeloSheet avoids full-screen hardware layer on android.R.id.content and resets downY on drag intercept
        String sheet = src("VeloSheet.java");
        String push = Velo125BarsTest.between(sheet, "    private void pushBack(boolean back) {",
                "    /** Slide-up entrance");
        assert push.contains(", false)") && !push.contains(", true)")
                : "pushBack scale must not allocate full-screen offscreen hardware layer over live WebView";
        String intercept = Velo125BarsTest.between(sheet, "        boolean intercept(MotionEvent ev) {",
                "        boolean touch(MotionEvent ev) {");
        assert intercept.contains("dragging = true;") && intercept.indexOf("downY = ev.getRawY();", intercept.indexOf("ACTION_MOVE")) > 0
                : "DragHelper must re-anchor downY at intercept so sheet never snaps downward by touchSlop/scroll distance";

        // 5. FullscreenVideoLayer storyboard scrub avoids per-move Bitmap.createBitmap allocations
        String fs = src("FullscreenVideoLayer.java");
        String crop = Velo125BarsTest.between(fs, "    private void showCroppedTile(", "    private void showThumbCard()");
        assert !crop.contains("Bitmap.createBitmap(") : "storyboard scrubbing must not allocate new Bitmaps on every ACTION_MOVE";

        // 6. VeloVideoScriptBuilder rAF-throttles posBar scroll listener
        String vsb = src("VeloVideoScriptBuilder.java");
        assert vsb.contains("posRaf") : "posBar scroll handler must be requestAnimationFrame-throttled";
    }

    static void testUiDisplayAndContrastFixes() throws Exception {
        // 1. TabSwitcherView header single-line & narrow-screen safety
        String tsw = src("TabSwitcherView.java");
        assert tsw.contains("newLbl.setSingleLine(true)")
                && tsw.contains("normalSegment.setSingleLine(true)")
                && tsw.contains("incognitoSegment.setSingleLine(true)")
                : "TabSwitcherView header pills must never wrap into deformed multi-line rows on 360dp phones";

        // 2. SiteCardMenu unclipped tool badges & live rotation max height
        String menu = src("SiteCardMenu.java");
        assert menu.contains("c.setClipToPadding(false)") : "tool tile badges must not have top 5dp chopped by padding clip";
        String mhs = Velo125BarsTest.between(menu, "    static final class MaxHeightScroll", "\n}");
        assert mhs.contains("getDisplayMetrics().heightPixels")
                : "MaxHeightScroll must adapt dynamically when rotating Portrait -> Landscape";

        // 3. VeloPageReader incognito chip contrast, dark play icon contrast & dynamic bottom margin
        String pr = src("VeloPageReader.java");
        assert !pr.contains("VeloTheme.accentSoft(act, false)")
                : "VeloPageReader chip must pass incognito flag instead of hardcoded false";
        assert pr.contains("BarChip.HERO_ICON_DARK")
                : "VeloPageReader play button must use dark foreground on pastel DARK_ACCENT";

        // 4. VeloSheet & CapsuleBar.MediaDeck dark accent contrast
        assert src("VeloSheet.java").contains("BarChip.HERO_ICON_DARK");
        assert src("CapsuleBar.java").contains("BarChip.HERO_ICON_DARK");

        // 5. VeloSheets navigation-bar inset for Android 15+ edge-to-edge
        String sheets = src("VeloSheets.java");
        assert sheets.contains("navigationBars()") : "VeloSheets must pad above navigation bar in edge-to-edge mode";

        // 6. VeloAssistantActivity landscape/IME header safety & unclipped voice Orb
        String as = src("VeloAssistantActivity.java");
        assert as.contains("row.setClipChildren(false)") : "composer row must not slice left 6dp off voice Orb";

        // 7. FullscreenVideoLayer edge-to-edge gradient scrims across camera cutouts
        String fs = src("FullscreenVideoLayer.java");
        assert !fs.contains("deck.setPadding(l, t, r, b)")
                : "deck must stay unpadded so topScrim/bottomScrim bleed edge-to-edge without cutout seam";

        // 8. VeloIncognitoReaderActivity dark theme, PlusMenu left-handed pivot, API 28-29 landscape cutout
        String man = read("app/AndroidManifest.xml");
        String incReader = Velo125BarsTest.between(man, "VeloIncognitoReaderActivity", "/>");
        assert incReader.contains("@style/VeloIncognitoTheme") : "Incognito reader must use dark VeloIncognitoTheme";
        assert !src("PlusMenu.java").contains("card.setPivotX(width);")
                : "PlusMenu must pivot from anchor X so left-handed mode blooms from the + button";
        String wia = src("WindowInsetsApplier.java");
        assert wia.contains("dc.getSafeInsetLeft()") && wia.contains("dc.getSafeInsetRight()")
                : "API 28-29 landscape cutout left/right insets must be respected";
    }

    static void testDeepBatteryOptimizations() throws Exception {
        // 1. Paused/ended fullscreen & cinema video releases FLAG_KEEP_SCREEN_ON
        String fs = src("FullscreenVideoLayer.java");
        assert fs.contains("boolean shouldHoldScreenOn()") : "FullscreenVideoLayer exposes active playback screen-on state";
        String act = src("VeloBrowserActivity.java");
        String keep = Velo125BarsTest.between(act, "    void syncKeepScreenOn() {", "    @Override");
        assert keep.contains("shouldHoldScreenOn()")
                : "paused/ended HTML5 fullscreen video must release FLAG_KEEP_SCREEN_ON";
        String cinema = src("VeloCinemaPlayerActivity.java");
        assert cinema.contains("clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)")
                : "Cinema player must release FLAG_KEEP_SCREEN_ON when paused or completed";

        // 2. FullscreenVideoLayer.poll stops firing in background / screen off
        String poll = Velo125BarsTest.between(fs, "    private final Runnable poll = new Runnable() {", "    };");
        assert poll.indexOf("postDelayed(") > poll.indexOf("getWindowVisibility() == VISIBLE")
                && !poll.trim().endsWith("postDelayed(this, deckShown || seekDragging ? 400L : 1000L);\n        }")
                : "FullscreenVideoLayer.poll must not reschedule 400-1000ms wakeups while window is hidden";

        // 3. VeloAudioDsp eliminates 1800ms continuous ADAPT_POLL wakeup loop
        String dsp = src("VeloAudioDsp.java");
        assert !dsp.contains("1800L") && dsp.contains("VOLUME_CHANGED_ACTION")
                : "VeloAudioDsp must use event-driven VOLUME_CHANGED_ACTION instead of 1.8s polling";

        // 4. SettingsMirror & VeloAssistantFx.Orb 20s IDLE_REST_MS + window focus gating
        String mirror = src("SettingsMirror.java");
        assert mirror.contains("IDLE_REST_MS") && mirror.contains("hasWindowFocus()")
                : "SettingsMirror must rest after 20s idle and when window loses focus";
        String afx = src("VeloAssistantFx.java");
        assert afx.contains("IDLE_REST_MS") && afx.contains("hasWindowFocus()")
                : "VeloAssistantFx.Orb must rest after 20s idle so LTPO screens drop refresh rate";

        // 5. NewTabPageView stops warpWatch when unfocused/backgrounded & drops infinite 500ms covered breathTick
        String ntp = src("NewTabPageView.java");
        assert !ntp.contains("postDelayed(this, 500)")
                : "NewTabPageView must not poll breathTick every 500ms while covered by search/switcher";
        String focus = Velo125BarsTest.between(ntp, "    public void onWindowFocusChanged(boolean hasWindowFocus) {", "    }");
        assert focus.contains("warpWatch") : "NewTabPageView must cancel 300ms warpWatch when losing window focus";

        // 6. VeloVideoScriptBuilder skips subtree MutationObserver scans on hidden tabs
        assert src("VeloVideoScriptBuilder.java").contains("document.hidden");
    }
}
