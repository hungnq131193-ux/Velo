package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/**
 * 1.2.8: swipe a tab card off the tab strip to close it; Velo's scripts stay out of bot-check pages
 * (sites behind Cloudflare); sites blocked by the network's DNS offer Secure DNS; closed tabs are taken
 * down after the motion; the "Hoàn tác" bar is its own class.
 */
public class Velo128Test {

    public static void main(String[] args) throws Exception {
        dismissMath();
        stripWiring();
        pageGuardRules();
        pageGuardWiring();
        blockCheckVerdicts();
        blockCheckWiring();
        smootherClose();
        undoBarModule();
        unblockRules();
        unblockWiring();
        unblockIncognitoSwipe();
        System.out.println("Velo128Test OK");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }

    static void dismissMath() {
        float h = 150f;
        float fling = 900f;
        // far enough closes, either direction
        assert VeloMotionSpec.stripDismissOnRelease(-70f, 0f, h, fling);
        assert VeloMotionSpec.stripDismissOnRelease(70f, 0f, h, fling);
        // short drag springs back
        assert !VeloMotionSpec.stripDismissOnRelease(-30f, -100f, h, fling);
        // short but flung away closes; flung back toward the row never closes
        assert VeloMotionSpec.stripDismissOnRelease(-30f, -1500f, h, fling);
        assert !VeloMotionSpec.stripDismissOnRelease(-70f, 2000f, h, fling) : "thrown back = keep";
        // a tiny wobble with speed is not a throw
        assert !VeloMotionSpec.stripDismissOnRelease(-10f, -3000f, h, fling);
        assert !VeloMotionSpec.stripDismissOnRelease(-70f, 0f, 0f, fling);
        assert VeloMotionSpec.stripDragAlpha(0f, h) == 1f;
        assert Math.abs(VeloMotionSpec.stripDragAlpha(-h, h) - 0.35f) < 1e-4;
        assert VeloMotionSpec.stripDragAlpha(-3 * h, h) == VeloMotionSpec.stripDragAlpha(-h, h) : "clamped";
        // the opening pull: no lift until the finger is well into the row, then 1:1
        float rowTop = 400f;
        assert VeloMotionSpec.STRIP_SCRUB_LIFT_START >= 1f : "sliding across the cards never lifts one";
        assert VeloMotionSpec.stripScrubLift(rowTop + 1f, rowTop, h, -1, VeloMotionSpec.STRIP_SCRUB_LIFT_START) == 0f;
        assert VeloMotionSpec.stripScrubLift(rowTop - 20f, rowTop, h, -1, VeloMotionSpec.STRIP_SCRUB_LIFT_START) > 19f;
        assert VeloMotionSpec.stripScrubLift(600f, rowTop, h, -1, 0.4f) == 0f : "finger still at the bar";
        assert VeloMotionSpec.stripScrubLift(rowTop + h * 0.6f, rowTop, h, -1, 0.4f) == 0f;
        assert Math.abs(VeloMotionSpec.stripScrubLift(rowTop + h * 0.6f - 50f, rowTop, h, -1, 0.4f) - 50f) < 1e-3;
        // top bar: the row is below, the finger pulls down past it
        assert VeloMotionSpec.stripScrubLift(rowTop + 10f, rowTop, h, 1, 0.4f) == 0f;
        assert Math.abs(VeloMotionSpec.stripScrubLift(rowTop + h * 0.4f + 30f, rowTop, h, 1, 0.4f) - 30f) < 1e-3;
        assert VeloMotionSpec.stripSelectionAfterClose(3, 1, 4) == 2;
        assert VeloMotionSpec.stripSelectionAfterClose(1, 3, 4) == 1;
        assert VeloMotionSpec.stripSelectionAfterClose(4, 4, 4) == 3;
        assert VeloMotionSpec.stripSelectionAfterClose(0, 0, 0) == -1;
    }

    static void stripWiring() throws Exception {
        String strip = src("TabStrip.java");
        assert strip.contains("void closeTab(int index);") : "host closes the tab";
        assert strip.contains("void scrubTo(float x, float y)") && strip.contains("VeloMotionSpec.stripScrubLift(");
        assert strip.contains("VeloMotionSpec.stripDismissOnRelease(dragDy, vy, cardH, flingPx)");
        String dismiss = Velo113FeaturesTest.body(strip, strip.indexOf("private void dismissCard("));
        assert dismiss.contains("ghostThumb = thumbs[index]") && dismiss.contains("pendingClose = index;")
                && !dismiss.contains("host.closeTab(") : "the card flies first; the tab closes after the motion";
        assert dismiss.contains("collapseFrom = index") && dismiss.contains("VeloMotionSpec.stripSelectionAfterClose(");
        String flush = Velo113FeaturesTest.body(strip, strip.indexOf("private void flushPendingClose()"));
        assert flush.contains("host.closeTab(i);") && flush.contains("loadTabs();");
        String frame = Velo113FeaturesTest.body(strip, strip.indexOf("private void frame()"));
        assert frame.contains("pendingClose >= 0 && !ghostOn && collapseFrom < 0") : "closed once everything is still";
        String down = strip.substring(strip.indexOf("case MotionEvent.ACTION_DOWN:"));
        assert down.indexOf("flushPendingClose();") < down.indexOf("downX = ev.getX();") : "a new touch sees the real list";
        String dismissNow = Velo113FeaturesTest.body(strip, strip.indexOf("void dismissNow()"));
        assert dismissNow.contains("flushPendingClose();") && dismissNow.contains("setVisibility(INVISIBLE);")
                && !dismissNow.contains("removeView(") : "kept in the tree, hidden: next pull opens at once";
        String end = Velo113FeaturesTest.body(strip, strip.indexOf("void endScrub(boolean cancelled)"));
        assert end.contains("liftArmed && dragIdx >= 0") && end.contains("enterTapMode();") : "strip stays open after a close";
        Velo113FeaturesTest.assertNoNewIn("TabStrip.java", "private void drawCard(");
        String swipe = src("ToolbarSwipeController.java");
        assert swipe.contains("host.stripScrub(ev.getX(), ev.getY());");
        String act = src("VeloBrowserActivity.java");
        String fromStrip = Velo113FeaturesTest.body(act, act.indexOf("private void closeTabFromStrip(int index)"));
        assert fromStrip.contains("closeTabAt(index);") && fromStrip.contains("wipeIncognitoAndFinish();")
                && fromStrip.contains("createNewTab(UrlClassifier.NTP_URL, true);") : "same rules as the tab switcher";
        String restore = Velo113FeaturesTest.body(act, act.indexOf("private void restoreClosedTab(ClosedTab c)"));
        assert restore.contains("tabStrip.reload();") : "Hoàn tác refreshes an open strip";
        String margin = Velo113FeaturesTest.body(act, act.indexOf("private int undoBarBottomMargin()"));
        assert margin.contains("tabStrip.farEdge()") : "the undo bar does not cover the cards";
        String covers = Velo113FeaturesTest.body(act, act.indexOf("private boolean overlayCoversPage()"));
        assert covers.contains("tabStrip") : "previews never copy the strip";
    }

    static void pageGuardRules() {
        assert VeloPageGuard.isCheckHost("challenges.cloudflare.com");
        assert VeloPageGuard.isCheckHost("newassets.hcaptcha.com") && VeloPageGuard.isCheckHost("hcaptcha.com");
        assert VeloPageGuard.isCheckHost("client-api.arkoselabs.com");
        assert VeloPageGuard.isCheckHost("geo.captcha-delivery.com");
        assert !VeloPageGuard.isCheckHost("example.ws") && !VeloPageGuard.isCheckHost("cloudflare.com");
        assert !VeloPageGuard.isCheckHost("nothcaptcha.com") : "suffix only at a dot";
        assert VeloPageGuard.isCheckUrl("https://example.ws/cdn-cgi/challenge-platform/h/g/orchestrate/chl_page/v1?ray=1");
        assert VeloPageGuard.isCheckUrl("https://www.google.com/recaptcha/api2/anchor?k=1");
        assert !VeloPageGuard.isCheckUrl("https://example.com/recaptcha/") : "/recaptcha/ only on Google";
        assert !VeloPageGuard.isCheckUrl("https://example.ws/vi/new");
        assert !VeloPageGuard.isCheckUrl(null) && !VeloPageGuard.isCheckUrl("https://example.ws");
        String p = VeloPageGuard.PRELUDE_JS;
        assert p.contains("'_cf_chl_opt'") && p.contains("g.off=true") && p.contains("delete window[K]")
                && p.contains("window[K]=v") : "the check's own assignment still lands as a plain property";
        assert p.contains("enumerable:false") && p.contains("window.top!==window.self") : "top page only, hidden guard";
        assert p.contains("for(var i=u.length-1;i>=0;i--)") : "undo in reverse order";
        assert VeloPageGuard.CHECK_FRAME_EXPR.contains("/(^|\\.)(challenges\\.cloudflare\\.com|hcaptcha\\.com|")
                : "JS regex escapes a dot once";
        String g = VeloPageGuard.guard("X();");
        assert g.startsWith("(function(){if(") && g.endsWith("X();})();") && VeloPageGuard.guard("").isEmpty();
        assert VeloPageGuard.OFF_EXPR.contains("window._cf_chl_opt") : "works without the document-start prelude";
    }

    static void pageGuardWiring() throws Exception {
        String act = src("VeloBrowserActivity.java");
        int prelude = act.indexOf("addDocumentStartScript(wv, VeloPageGuard.PRELUDE_JS, new String[]{\"*\"})");
        int frame = act.indexOf("VeloPageGuard.guard(VeloVideoBridge.buildFrameScript(this))");
        int blob = act.indexOf("addDocumentStartScript(wv, VeloPageGuard.guard(BLOB_KEEP_JS)");
        int xhr = act.indexOf("VeloPageGuard.guard(VeloXhrRelay.SHIM_JS)");
        assert prelude > 0 && prelude < frame && frame < blob && blob < xhr : "the prelude runs first";
        assert act.contains("VeloPageGuard.onCheckPage(\"function(){URL.revokeObjectURL=R;HTMLAnchorElement.prototype.click=C;}\")");
        String inject = Velo113FeaturesTest.body(act, act.indexOf("private void injectShieldsAndMediaScripts("));
        assert inject.contains("VeloPageGuard.isCheckUrl(url)") && inject.contains("VeloPageGuard.OFF_EXPR")
                && inject.contains("!\"true\".equals(off)") && inject.contains("injectPageScriptsNow(view, url)");
        String relay = VeloXhrRelay.SHIM_JS;
        assert relay.contains("u.pathname.indexOf('/cdn-cgi/')!==0") : "the bot check is never relayed";
        assert relay.contains("P.open=O;P.setRequestHeader=S;P.send=D;") : "undo registered";
        assert src("VeloPasswordBridge.java").contains("VeloPageGuard.guard(pageScript(b.token))");
    }

    static void blockCheckVerdicts() {
        assert VeloBlockCheck.isBogusIpv4("0.0.0.0") && VeloBlockCheck.isBogusIpv4("127.0.0.1")
                && VeloBlockCheck.isBogusIpv4("10.1.2.3") && VeloBlockCheck.isBogusIpv4("192.168.1.1")
                && VeloBlockCheck.isBogusIpv4("172.20.0.1") && VeloBlockCheck.isBogusIpv4(null);
        assert !VeloBlockCheck.isBogusIpv4("104.20.31.186") && !VeloBlockCheck.isBogusIpv4("172.66.167.65")
                && !VeloBlockCheck.isBogusIpv4("2606:4700::1");
        assert VeloBlockCheck.verdict(Collections.<String>emptyList(), "104.20.31.186") == VeloBlockCheck.DNS_BLOCKED;
        assert VeloBlockCheck.verdict(Arrays.asList("0.0.0.0"), "104.20.31.186") == VeloBlockCheck.DNS_BLOCKED;
        assert VeloBlockCheck.verdict(Arrays.asList("127.0.0.1", "::1"), "104.20.31.186") == VeloBlockCheck.DNS_BLOCKED;
        assert VeloBlockCheck.verdict(Arrays.asList("104.20.31.186"), "104.20.31.186") == VeloBlockCheck.SAME;
        assert VeloBlockCheck.verdict(Arrays.asList("172.66.167.65"), "104.20.31.186") == VeloBlockCheck.SAME
                : "another real address (CDN) is not a block";
        assert VeloBlockCheck.verdict(Collections.<String>emptyList(), null) == VeloBlockCheck.UNKNOWN : "offline";
        assert VeloBlockCheck.worthChecking(-2) && VeloBlockCheck.worthChecking(-6) && VeloBlockCheck.worthChecking(-11);
        assert !VeloBlockCheck.worthChecking(-12) && !VeloBlockCheck.worthChecking(0);
    }

    static void blockCheckWiring() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String offer = Velo113FeaturesTest.body(act, act.indexOf("private void maybeOfferSecureDnsFor("));
        assert offer.contains("host.equals(blockCheckedHost)") && offer.contains("VeloUnblock.routeAfterFailure(host,")
                : "once per host, the proxy first";
        String fallback = Velo113FeaturesTest.body(act, act.indexOf("private void offerSecureDnsIfBlocked("));
        assert fallback.contains("VeloDnsVpnService.isRunning()") && fallback.contains("isIncognitoMode()")
                : "the Secure DNS offer only when it is off";
        assert fallback.contains("VeloBlockCheck.DNS_BLOCKED") && fallback.contains("\"Mở bằng DNS bảo mật\"");
        assert fallback.contains("verdict == VeloBlockCheck.UNKNOWN && h.equals(blockCheckedHost)")
                && fallback.contains("blockCheckedHost = null;") : "a DoH timeout does not lock the host out";
        String open = Velo113FeaturesTest.body(act, act.indexOf("private void openThroughSecureDns("));
        assert open.contains("VeloConfig.setDnsEnabled(this, true);") && open.contains("syncFromSettings(this, true)")
                && open.contains("tab.webView.loadUrl(url)");
        assert act.contains("if (VeloBlockCheck.worthChecking(errCode)) {");
        String check = src("VeloBlockCheck.java");
        assert check.contains("VeloExecutors.net(") && check.contains("c.closeAll();") : "off the UI thread, sockets closed";
    }

    static void smootherClose() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String close = Velo113FeaturesTest.body(act, act.indexOf("private void closeTabAt(int index)"));
        assert close.contains("retireClosedWebView(removed);") && !close.contains("destroyTabWebView(removed)");
        String retire = Velo113FeaturesTest.body(act, act.indexOf("private void retireClosedWebView("));
        assert retire.contains("wv.setWebViewClient(new WebViewClient());") && retire.contains("wv.setWebChromeClient(null);")
                : "no callbacks reach the closed tab";
        assert retire.contains("wv.loadUrl(\"about:blank\");") : "sound stops at once";
        assert retire.contains("rootStack.postDelayed(finish, 450L);") && retire.contains("wv.destroy();");
        assert !retire.contains("saveState") : "a closed tab keeps no page state";
        String open = Velo113FeaturesTest.body(act, act.indexOf("private void openTabStrip("));
        assert open.contains("tabStrip.refreshThumbs();") : "the current card gets its fresh preview";
    }

    static void undoBarModule() throws Exception {
        String bar = src("UndoBar.java");
        assert bar.contains("void show(String message, String actionLabel, final Runnable action, long showMs)");
        assert bar.contains("hide(false);\n                action.run();") : "action closes the bar first";
        String act = src("VeloBrowserActivity.java");
        assert !act.contains("new LinearLayout(this);\n        bar.setOrientation") : "moved out of the activity";
        assert act.contains("undoBar().show(message, actionLabel, undo, showMs);");
    }

    static void unblockRules() {
        assert VeloUnblock.allBogus(Arrays.asList("127.0.0.1")) : "Viettel answers blocked sites with 127.0.0.1";
        assert VeloUnblock.allBogus(Arrays.asList("0.0.0.0", "::"));
        assert !VeloUnblock.allBogus(Arrays.asList("127.0.0.1", "104.20.31.186"));
        assert !VeloUnblock.allBogus(Collections.<String>emptyList()) : "no answer is offline, not a block";
        assert !VeloUnblock.allBogus(Arrays.asList("2606:4700::6810:1fba"));
        String[] t = VeloUnblock.parseTarget("CONNECT example.ws:443 HTTP/1.1");
        assert "example.ws".equals(t[0]) && "443".equals(t[1]) && t[2] == null;
        t = VeloUnblock.parseTarget("GET http://example.ws:8080/vi/new?x=1 HTTP/1.1");
        assert "example.ws".equals(t[0]) && "8080".equals(t[1]) && "/vi/new?x=1".equals(t[2]);
        t = VeloUnblock.parseTarget("GET http://example.ws HTTP/1.1");
        assert "80".equals(t[1]) && "/".equals(t[2]);
        t = VeloUnblock.parseTarget("CONNECT [2606:4700::1]:443 HTTP/1.1");
        assert "2606:4700::1".equals(t[0]) && "443".equals(t[1]);
        assert VeloUnblock.parseTarget("GET /relative HTTP/1.1") == null && VeloUnblock.parseTarget("junk") == null;
        String[] pats = VeloUnblock.proxyPatterns(Arrays.asList("example.ws", "phimmoi.net"));
        assert Arrays.asList(pats).equals(Arrays.asList("example.ws", "*.example.ws", "phimmoi.net", "*.phimmoi.net"));
        assert "example.ws".equals(VeloUnblock.siteOf("www.example.ws"));
        assert VeloUnblock.isLocalName("router") && VeloUnblock.isLocalName("nas.local") && !VeloUnblock.isLocalName("example.ws");
        assert VeloUnblock.isIpLiteral("192.168.1.1") && VeloUnblock.isIpLiteral("::1") && !VeloUnblock.isIpLiteral("example.ws");
        assert VeloUnblock.parseSites(" example.ws,phimmoi.net,,example.ws,bad/x").equals(Arrays.asList("example.ws", "phimmoi.net"));
    }

    static void unblockWiring() throws Exception {
        String u = src("VeloUnblock.java");
        String serve = Velo113FeaturesTest.body(u, u.indexOf("private static void serve(Socket client)"));
        assert serve.contains("if (!routed && !everything)") && serve.contains("403 Forbidden") : "not an open proxy";
        assert serve.contains("dohLookup(host)") && serve.contains("200 Connection Established");
        assert u.contains("new ServerSocket(0, 64, InetAddress.getByName(\"127.0.0.1\"))") : "loopback only";
        String pre = Velo113FeaturesTest.body(u, u.indexOf("static boolean precheck(String url)"));
        assert pre.indexOf("allBogus(sys)") < pre.indexOf("dohLookup(host)") : "DoH only when the network lied";
        assert pre.contains("isLocalName(host)") && pre.contains("CHECKED.containsKey(host)");
        assert !Velo113FeaturesTest.body(u, u.indexOf("static boolean isActive()")).contains("VeloDnsVpnService")
                : "1.2.8: Secure DNS does not get past the TLS name check, the proxy stays on";
        assert u.contains("!incognito") : "incognito never writes the site list";
        String act = src("VeloBrowserActivity.java");
        assert act.contains("VeloUnblock.init(this, isIncognitoMode());");
        int ad = act.indexOf("return ShieldsEngine.createBlockedResponse(request);\n                }\n                if (request.isForMainFrame() || isFrameRequest(request)) {");
        assert ad > 0 && act.indexOf("VeloUnblock.precheck(") > ad : "ad-block first, then the DNS check";
        String offer = Velo113FeaturesTest.body(act, act.indexOf("private void maybeOfferSecureDnsFor("));
        String failed = Velo113FeaturesTest.body(u, u.indexOf("static void routeAfterFailure("));
        assert failed.contains("dohLookup(host)") && failed.contains("routeAndThen(host, reload)")
                : "any failed connection with a public DoH address is routed";
        String compat = src("VeloWebViewCompat.java");
        assert compat.contains("FEATURE_PROXY_REVERSE") && compat.contains("boolean.class), rules, hosts, listener, direct, Boolean.TRUE)");
        assert src("VeloSettingsActivity.java").contains("\"Vượt chặn nhà mạng\"");
    }

    static void unblockIncognitoSwipe() throws Exception {
        // TLS hello split through the server name
        byte[] hello = sampleHello("example.ws");
        int[] cuts = VeloUnblock.helloCuts(hello, hello.length);
        assert cuts != null && cuts.length == 2 && cuts[0] == 2;
        int sni = VeloUnblock.serverNameOffset(hello, 5, hello.length);
        assert new String(hello, sni, 10, "US-ASCII").equals("example.ws") : "found the name";
        assert cuts[1] > sni - 5 && cuts[1] < sni - 5 + 10 : "cut inside the name";
        assert VeloUnblock.helloCuts(new byte[]{0x17, 3, 3, 0, 2, 1, 1}, 7) == null : "not a handshake";
        hello[0] = 0x17;
        assert VeloUnblock.helloCuts(hello, hello.length) == null;
        String u = src("VeloUnblock.java");
        assert u.contains("upstream.setTcpNoDelay(true);") && u.contains("copy(a, b, true);");
        assert u.contains("new java.util.concurrent.ThreadPoolExecutor(") : "connection threads are reused";
        String doh = Velo113FeaturesTest.body(u, u.indexOf("private static synchronized DoHClient doh("));
        assert doh.indexOf("PROVIDER_GOOGLE") > 0;
        String act = src("VeloBrowserActivity.java");
        assert act.contains("VeloUnblock.precheckAsync(request.getUrl().toString());");
        assert act.contains("if (VeloUnblock.precheck(docUrl) && request.isForMainFrame()) {")
                : "the first request, made before the proxy, is dropped and loaded again";
        assert src("VeloXhrRelay.java").contains("VeloUnblock.proxyFor(UrlClassifier.extractHost(url))");
        String ssl = act.substring(act.indexOf("public void onReceivedSslError("));
        ssl = ssl.substring(0, ssl.indexOf("new AlertDialog.Builder"));
        assert ssl.contains("if (VeloUnblock.canRoute(sslHost)) {") && ssl.contains("handler.cancel();");
        // incognito
        assert act.indexOf("new Intent(VeloBrowserActivity.this, VeloIncognitoActivity.class)")
                == act.lastIndexOf("new Intent(VeloBrowserActivity.this, VeloIncognitoActivity.class)")
                && !act.contains("new Intent(this, VeloIncognitoActivity.class)") : "every way in plays the night";
        String ecl = Velo113FeaturesTest.body(act, act.indexOf("private void openIncognitoWithEclipse(String initialUrl)"));
        assert ecl.contains("ActivityOptions.makeCustomAnimation(") && ecl.contains("VeloMotion.startActivity(this, i);");
        String inc = src("VeloIncognitoActivity.java");
        assert inc.contains("overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)");
        assert Velo113FeaturesTest.body(inc, inc.indexOf("protected void wipeIncognitoAndFinish()"))
                .contains("IncognitoSessionStore.wipe(this);");
        assert Velo113FeaturesTest.body(inc, inc.indexOf("protected void onDestroy()"))
                .contains("if (!IncognitoSessionStore.hasSession(this)) {") : "leaving keeps the session";
        String persist = Velo113FeaturesTest.body(act, act.indexOf("private void persistNormalTabs()"));
        assert persist.contains("IncognitoSessionStore.saveAsync(this, list,");
        String back = Velo113FeaturesTest.body(act, act.indexOf("public void onBackPressed()"));
        assert back.contains("switchToNormalTabs();") : "1.2.9: Back goes to the normal tabs, keeping incognito";
        java.util.List<BrowserStorage.TabState> tabs = new java.util.ArrayList<BrowserStorage.TabState>();
        tabs.add(new BrowserStorage.TabState("a", "New", UrlClassifier.NTP_URL));
        assert !IncognitoSessionStore.worthKeeping(tabs) : "a blank incognito is not kept";
        tabs.add(new BrowserStorage.TabState("b", "Phim", "https://example.ws/"));
        assert IncognitoSessionStore.worthKeeping(tabs);
        String store = src("IncognitoSessionStore.java");
        assert store.contains("AES/GCM/NoPadding") && store.contains("\"AndroidKeyStore\"")
                && store.contains("getNoBackupFilesDir()") && store.contains("ks.deleteEntry(ALIAS)");
        String spec = src("VeloMotionSpec.java");
        assert Math.abs(VeloMotionSpec.perFrame(0.28f, 1f) - 0.28f) < 1e-4;
        assert VeloMotionSpec.perFrame(0.28f, 0.5f) < 0.28f && VeloMotionSpec.frameSteps(1000L) == 2f;
        assert spec.contains("STRIP_SCRUB_LIFT_START");
        String sw = src("ToolbarSwipeController.java");
        assert sw.contains("&& host.tabCount() > 1)") : "one tab: strip yes, carousel no";
    }

    /** A minimal TLS 1.2-style ClientHello record with only a server_name extension. */
    static byte[] sampleHello(String host) throws Exception {
        java.io.ByteArrayOutputStream ext = new java.io.ByteArrayOutputStream();
        byte[] h = host.getBytes("US-ASCII");
        int listLen = 1 + 2 + h.length;
        ext.write(new byte[]{0, 0, (byte) ((listLen + 2) >> 8), (byte) (listLen + 2), (byte) (listLen >> 8), (byte) listLen, 0,
                (byte) (h.length >> 8), (byte) h.length});
        ext.write(h);
        byte[] e = ext.toByteArray();
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        body.write(new byte[]{3, 3});
        body.write(new byte[32]);
        body.write(0); // session id
        body.write(new byte[]{0, 2, 0x13, 0x01}); // one cipher suite
        body.write(new byte[]{1, 0}); // compression
        body.write(new byte[]{(byte) (e.length >> 8), (byte) e.length});
        body.write(e);
        byte[] b = body.toByteArray();
        java.io.ByteArrayOutputStream hs = new java.io.ByteArrayOutputStream();
        hs.write(new byte[]{1, 0, (byte) (b.length >> 8), (byte) b.length});
        hs.write(b);
        byte[] m = hs.toByteArray();
        java.io.ByteArrayOutputStream rec = new java.io.ByteArrayOutputStream();
        rec.write(new byte[]{0x16, 3, 1, (byte) (m.length >> 8), (byte) m.length});
        rec.write(m);
        return rec.toByteArray();
    }
}
