package com.netease.cloudmusic;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** 1.0.3: smoothness work (no UI-thread captures/reads), shared motion spec, password capture rules. */
public class Velo103FeaturesTest {

    private static final String SRC = "app/src/com/netease/cloudmusic/";

    public static void main(String[] args) throws Exception {
        testMotionSpec();
        testTabSwitcherDiff();
        testNoUiThreadThumbnailOnSwitch();
        testOmniboxUsesPreloadedData();
        testStorageGenerations();
        testWindowBackgroundNoFlash();
        testPasswordScriptSafety();
        testVaultScreenSecurity();
        testScreenTransitionsRegistered();
        System.out.println("ALL_VELO_103_FEATURES_TESTS_PASSED");
    }

    private static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File(SRC + name).toPath()), StandardCharsets.UTF_8);
    }

    private static String res(String path) throws Exception {
        return new String(Files.readAllBytes(new File("app/res/" + path).toPath()), StandardCharsets.UTF_8);
    }

    private static void testMotionSpec() {
        assert VeloMotionSpec.durationFor(VeloMotionSpec.MODE_FULL, 160, false) == 160;
        assert VeloMotionSpec.durationFor(VeloMotionSpec.MODE_FULL, 160, true) == 112 : "hide = 70%";
        assert VeloMotionSpec.durationFor(VeloMotionSpec.MODE_FULL, 220, true) == 154;
        assert VeloMotionSpec.durationFor(VeloMotionSpec.MODE_REDUCED, 220, false) == 132;
        assert VeloMotionSpec.durationFor(VeloMotionSpec.MODE_OFF, 220, false) == 0 : "off = instant";
        assert VeloMotionSpec.PRESS_MS == 90 && VeloMotionSpec.SMALL_MS == 160 && VeloMotionSpec.LARGE_MS == 220
                && VeloMotionSpec.SCREEN_MS == 250 && VeloMotionSpec.PRESS_SCALE == 0.96f;
        assert VeloMotionSpec.STAGGER_MS == 15 && VeloMotionSpec.STAGGER_MAX == 6;
    }

    private static void testTabSwitcherDiff() throws Exception {
        List<TabSwitcherView.TabCardModel> next = new ArrayList<TabSwitcherView.TabCardModel>();
        next.add(new TabSwitcherView.TabCardModel("a", 0, "A", "https://a.vn", null, 0, true));
        next.add(new TabSwitcherView.TabCardModel("c", 1, "C", "https://c.vn", null, 0, false));
        Set<String> stale = TabSwitcherView.staleIds(Arrays.asList("a", "b", "c", "d"), next);
        assert stale.equals(new java.util.LinkedHashSet<String>(Arrays.asList("b", "d"))) : stale;
        String ts = src("TabSwitcherView.java");
        assert !ts.contains("removeAllViews()") : "switcher must not rebuild every card";
        assert ts.contains("LayoutTransition") && ts.contains("SwipeToClose");
    }

    private static void testNoUiThreadThumbnailOnSwitch() throws Exception {
        String a = src("VeloBrowserActivity.java");
        int sw = a.indexOf("private void switchToTab(int index) {");
        String body = a.substring(sw, a.indexOf("\n    }\n", sw));
        assert !body.contains("source.draw") && !body.contains("captureThumbnailSoftware") : "no redraw on switch";
        assert !body.contains("captureThumbnail") : "no capture of any kind while switching tabs";
        assert a.contains("setOnScrollChangeListener") : "preview refreshed when scrolling settles";
        assert a.contains("overlayCoversPage()") : "never copy the window while a Velo layer covers the page";
        assert body.contains("ntpView.refreshIfStale()") && !body.contains("ntpView.rebuild()");
        assert a.contains("PixelCopy.request(getWindow()") && a.contains("addIdleHandler");
        assert a.contains("postVisualStateCallback") : "cover until first frame (no white flash)";
        int show = a.indexOf("private void showTabSwitcher() {");
        String sb = a.substring(show, a.indexOf("\n    }\n", show));
        assert !sb.contains("captureThumbnailSoftware") && !sb.contains("captureActiveTabThumbnail");
    }

    private static void testOmniboxUsesPreloadedData() throws Exception {
        String o = src("OmniboxOverlay.java");
        int s = o.indexOf("public void show(String currentUrl, String currentTitle) {");
        String body = o.substring(s, o.indexOf("\n    }\n", s));
        assert !body.contains("storage.load") : "show() must not read files on the UI thread";
        assert o.contains("BACKGROUND_FILTER_THRESHOLD = 300");
        int c = o.indexOf("private List<RowItem> collectLocalMatches(String q) {");
        String cb = o.substring(c, o.indexOf("\n    }\n", c));
        assert !cb.contains("storage.load");
    }

    private static void testStorageGenerations() throws Exception {
        File dir = Files.createTempDirectory("velo-gen").toFile();
        BrowserStorage st = new BrowserStorage(dir);
        long g0 = BrowserStorage.suggestionGeneration();
        long s0 = BrowserStorage.generation("velo_shortcuts.tsv");
        st.toggleBookmark("A", "https://a.vn");
        assert BrowserStorage.suggestionGeneration() > g0;
        st.saveTabs(new ArrayList<BrowserStorage.TabState>(), false);
        long g1 = BrowserStorage.suggestionGeneration();
        st.saveTabs(new ArrayList<BrowserStorage.TabState>(), false);
        assert BrowserStorage.suggestionGeneration() == g1 : "tab saves must not invalidate suggestions";
        st.saveShortcuts(new ArrayList<BrowserStorage.ShortcutItem>());
        assert BrowserStorage.generation("velo_shortcuts.tsv") > s0;
    }

    private static void testWindowBackgroundNoFlash() throws Exception {
        for (String f : new String[]{"values/styles.xml", "values-night/styles.xml", "values-v29/styles.xml"}) {
            assert res(f).contains("android:windowBackground") : f;
        }
        assert res("values/colors.xml").contains("#FFFFFFFF") && res("values-night/colors.xml").contains("#FF121317");
        assert VeloTheme.LIGHT_BG == 0xFFFFFFFF && VeloTheme.DARK_BG == 0xFF121317;
    }

    private static void testPasswordScriptSafety() {
        String js = VeloPasswordBridge.pageScript("tok123");
        assert js.contains("input[type=password]") && js.contains("vis(") : "only visible password fields";
        assert js.contains("dispatchEvent(new Event('input'") && js.contains("'change'");
        assert js.contains("if(tok!==T)return 0") : "fill needs the session token";
        String q = VeloPasswordBridge.jsString("a\"b</script> \\");
        assert q.equals("\"a\\\"b\\u003c/script\\u003e\\u2028\\\\\"") : q;
        assert !VeloPasswordBridge.canFill("https://a.vn", "https://a.vn.evil.com/", true);
    }

    private static void testVaultScreenSecurity() throws Exception {
        String v = src("VeloVaultActivity.java");
        assert v.contains("FLAG_SECURE");
        assert v.contains("CLIP_CLEAR_MS = 30_000L");
        assert v.contains("MIN_MASTER_LEN = 10");
        String k = src("VeloVaultKeystore.java");
        assert k.contains("setInvalidatedByBiometricEnrollment(true)") && k.contains("setIsStrongBoxBacked(true)");
        assert k.contains("BiometricPrompt.CryptoObject(cipher)") && k.contains("createConfirmDeviceCredentialIntent");
        String vault = src("VeloVault.java");
        assert vault.contains("AUTO_LOCK_MS = 5L * 60L * 1000L") && vault.contains("ACTION_SCREEN_OFF");
        for (String f : new String[]{"VeloVault.java", "VeloVaultActivity.java", "VeloPasswordBridge.java", "VeloVaultStore.java"}) {
            String s = src(f);
            assert !s.matches("(?s).*VeloLog\\.[iwe]\\([^;]*(password|pass\\b|pw\\b|e\\.password).*") : "no secrets in logs: " + f;
        }
        String manifest = new String(Files.readAllBytes(new File("app/AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        assert manifest.contains("USE_BIOMETRIC") && manifest.contains("VeloVaultActivity");
        assert manifest.contains("android:allowBackup=\"false\"") : "vault files never go to the system backup";
    }

    private static void testScreenTransitionsRegistered() throws Exception {
        for (String f : new String[]{"VeloSettingsActivity.java", "VeloDownloadsActivity.java", "VeloSecureDnsActivity.java",
                "VeloShieldsActivity.java", "VeloGoogleSyncActivity.java", "VeloVaultActivity.java"}) {
            String s = src(f);
            assert s.contains("VeloMotion.onScreenCreated(this)") && s.contains("VeloMotion.onScreenFinished(this)") : f;
        }
        String m = src("VeloMotion.java");
        assert m.contains("overrideActivityTransition") && m.contains("overridePendingTransition");
        assert m.contains("areAnimatorsEnabled") : "system 'remove animations' honoured";
        for (String a : new String[]{"velo_screen_enter", "velo_screen_exit", "velo_screen_pop_enter", "velo_screen_pop_exit"}) {
            assert new File("app/res/anim/" + a + ".xml").isFile() : a;
        }
    }
}
