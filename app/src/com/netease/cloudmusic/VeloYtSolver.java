package com.netease.cloudmusic;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Solves YouTube's stream-URL challenges ("sig" and "n") the way yt-dlp does, with the bundled
 * yt-dlp-ejs solver (public domain; bundles meriyah ISC and astring MIT) from {@code assets/ytsolver}, run
 * against YouTube's 8-digit STS TV tcl player script in a hidden WebView.
 *
 * <p>The raw player script (~2.9 MB) and its preprocessed solver snippet are cached per player version in
 * {@code cacheDir/ytplayer}; warm solves complete in ~300 ms without re-parsing the full player AST.
 */
final class VeloYtSolver {

    private static final String TAG = "VeloYtSolver";
    static final String HOST = "https://velo-solver.invalid/";
    private static final Pattern PLAYER_ID = Pattern.compile("player\\\\?/([0-9a-fA-F]{8})\\\\?/");
    private static final Pattern STS = Pattern.compile("(?:signatureTimestamp|sts)\\s*:\\s*(\\d{5,8})");

    private VeloYtSolver() {
    }

    /** Player version id (8 hex) from the iframe API script, or null. */
    static String playerIdFrom(String iframeApi) {
        if (iframeApi == null) {
            return null;
        }
        Matcher m = PLAYER_ID.matcher(iframeApi);
        return m.find() ? m.group(1) : null;
    }

    /** signatureTimestamp (5 or 8 digits) the player request must carry for this player script; -1 when absent. */
    static int stsFrom(String playerJs) {
        if (playerJs == null) {
            return -1;
        }
        Matcher m = STS.matcher(playerJs);
        if (!m.find()) {
            return -1;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** TVHTML5 (FORCE_STS_SUFFIX '001') requires the 8-digit STS tcl player variant. */
    static String playerUrl(String id) {
        return "https://www.youtube.com/s/player/" + id + "/tv-player-ias-tcl.vflset/tv-player-ias-tcl.js";
    }

    static String fallbackPlayerUrl(String id) {
        return "https://www.youtube.com/s/player/" + id + "/player_ias_tcl.vflset/en_US/base.js";
    }

    /** Input for {@code jsc.default}: one "sig" and one "n" request. */
    static String requestJson(List<String> sigs, List<String> ns) {
        StringBuilder b = new StringBuilder("[");
        b.append("{\"type\":\"sig\",\"challenges\":").append(jsonArray(sigs)).append("},");
        b.append("{\"type\":\"n\",\"challenges\":").append(jsonArray(ns)).append("}]");
        return b.toString();
    }

    private static String jsonArray(List<String> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            b.append(i > 0 ? "," : "").append(MiniJson.quote(l.get(i)));
        }
        return b.append(']').toString();
    }

    /** Extracts {@code preprocessed_player} from a cold solver output so future solves skip AST parsing. */
    static String extractPreprocessed(String out) {
        Object root = MiniJson.parse(out);
        if (root == null || !"result".equals(MiniJson.str(MiniJson.get(root, "type")))) {
            return null;
        }
        String pre = MiniJson.str(MiniJson.get(root, "preprocessed_player"));
        return pre != null && !pre.isEmpty() ? pre : null;
    }

    /** Parses the solver output into {sigMap, nMap}; null when the solver reported an error. */
    @SuppressWarnings("unchecked")
    static Map<String, String>[] parseOutput(String out) {
        Object root = MiniJson.parse(out);
        if (root == null || !"result".equals(MiniJson.str(MiniJson.get(root, "type")))) {
            return null;
        }
        List<Object> responses = MiniJson.arr(MiniJson.get(root, "responses"));
        if (responses == null || responses.size() != 2) {
            return null;
        }
        Map<String, String>[] maps = new Map[2];
        for (int k = 0; k < 2; k++) {
            maps[k] = new HashMap<String, String>();
            Object r = responses.get(k);
            if (!"result".equals(MiniJson.str(MiniJson.get(r, "type")))) {
                continue;
            }
            Object data = MiniJson.get(r, "data");
            if (data instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) data).entrySet()) {
                    if (e.getValue() instanceof String) {
                        maps[k].put(e.getKey(), (String) e.getValue());
                    }
                }
            }
        }
        return maps;
    }

    static final String PAGE = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
            + "<script src=\"lib.js\"></script>"
            + "<script>function require(n){var l=(lib&&lib.lib)?lib.lib:lib;var r=l[n];if(!r)throw 'Missing library: '+n;return r;}"
            + "if(typeof structuredClone!=='function'){window.structuredClone=function(x){return JSON.parse(JSON.stringify(x));};}"
            + "</script><script src=\"core.js\"></script>"
            + "<script>window.__veloSolveAsync=function(reqs,isPre){"
            + "var path=isPre?'pre.txt':'player.txt';"
            + "fetch(path).then(function(r){if(!r.ok)throw 'HTTP '+r.status;return r.text();}).then(function(txt){"
            + "var arg=isPre?{type:'preprocessed',preprocessed_player:txt,requests:reqs}"
            + ":{type:'player',player:txt,requests:reqs,output_preprocessed:true};"
            + "var res=JSON.stringify(jsc.default(arg));"
            + "if(window.__veloOut)window.__veloOut.done(res);"
            + "}).catch(function(e){if(window.__veloOut)window.__veloOut.done(JSON.stringify({type:'error',error:String(e)}));});"
            + "};</script></head><body></body></html>";

    // ------------------------------------------------------------------ device side

    static File preprocessedFile(File playerFile) {
        return new File(playerFile.getParentFile(), playerFile.getName() + ".pre");
    }

    /** The cached 8-digit STS tcl player script for {@code id}, downloading it (and dropping older ones) when needed. */
    static File player(Context ctx, String id) throws IOException {
        File dir = new File(ctx.getCacheDir(), "ytplayer");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cache dir");
        }
        File f = new File(dir, id + "_tcl.js");
        if (f.isFile() && f.length() > 100_000) {
            return f;
        }
        File[] old = dir.listFiles();
        if (old != null) {
            for (File o : old) {
                if (!o.delete()) {
                    VeloLog.i(TAG, "old player kept: " + o.getName());
                }
            }
        }
        IOException firstErr = null;
        for (String u : new String[]{playerUrl(id), fallbackPlayerUrl(id)}) {
            try {
                downloadPlayerTo(u, dir, id, f);
                return f;
            } catch (IOException e) {
                if (firstErr == null) {
                    firstErr = e;
                }
            }
        }
        throw firstErr != null ? firstErr : new IOException("player download failed");
    }

    private static void downloadPlayerTo(String url, File dir, String id, File dest) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12_000);
        c.setReadTimeout(30_000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0 Mobile Safari/537.36");
        try {
            if (c.getResponseCode() != 200) {
                throw new IOException("player HTTP " + c.getResponseCode());
            }
            File tmp = new File(dir, id + ".part");
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int r;
                long total = 0;
                while ((r = in.read(buf)) != -1) {
                    out.write(buf, 0, r);
                    total += r;
                    if (total > 20L * 1024 * 1024) {
                        throw new IOException("player too large");
                    }
                }
            }
            if (!tmp.renameTo(dest)) {
                throw new IOException("player rename");
            }
        } finally {
            c.disconnect();
        }
    }

    static String readText(File f, int max) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream((int) Math.min(f.length(), max));
            byte[] buf = new byte[32768];
            int r;
            while ((r = in.read(buf)) != -1 && b.size() < max) {
                b.write(buf, 0, r);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void savePreprocessed(File preFile, String pre) {
        if (pre == null || pre.isEmpty()) {
            return;
        }
        File tmp = new File(preFile.getParentFile(), preFile.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(pre.getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(preFile)) {
                VeloLog.i(TAG, "preprocessed cache rename skipped");
            }
        } catch (IOException e) {
            VeloLog.w(TAG, "preprocessed cache write", e);
        }
    }

    /**
     * Runs the solver in a hidden WebView (from a worker thread; waits up to {@code timeoutMs}).
     * Uses cached preprocessed player when available, falling back to raw player if needed.
     */
    static Map<String, String>[] solve(final Context ctx, final File playerFile, final List<String> sigs,
                                       final List<String> ns, long timeoutMs) {
        File preFile = preprocessedFile(playerFile);
        boolean hasPre = preFile.isFile() && preFile.length() > 256;
        if (hasPre) {
            Map<String, String>[] warm = runInWebView(ctx, playerFile, preFile, sigs, ns, true, timeoutMs);
            if (warm != null) {
                return warm;
            }
            if (!preFile.delete()) {
                VeloLog.i(TAG, "stale preprocessed kept");
            }
        }
        return runInWebView(ctx, playerFile, preFile, sigs, ns, false, timeoutMs);
    }

    private static final class OutBridge {
        private final String[] out;
        private final CountDownLatch done;

        OutBridge(String[] out, CountDownLatch done) {
            this.out = out;
            this.done = done;
        }

        @JavascriptInterface
        public void done(String json) {
            out[0] = json;
            done.countDown();
        }
    }

    private static Map<String, String>[] runInWebView(final Context ctx, final File playerFile,
                                                      final File preFile, final List<String> sigs,
                                                      final List<String> ns, final boolean usePre,
                                                      long timeoutMs) {
        final Context app = ctx.getApplicationContext();
        final CountDownLatch done = new CountDownLatch(1);
        final String[] out = new String[1];
        final WebView[] holder = new WebView[1];
        final Handler main = new Handler(Looper.getMainLooper());
        final String call = "window.__veloSolveAsync(" + requestJson(sigs, ns) + "," + (usePre ? "true" : "false") + ")";
        main.post(new Runnable() {
            @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
            @Override
            public void run() {
                try {
                    final WebView wv = new WebView(app);
                    holder[0] = wv;
                    wv.getSettings().setJavaScriptEnabled(true);
                    wv.getSettings().setAllowFileAccess(false);
                    wv.getSettings().setAllowContentAccess(false);
                    wv.getSettings().setBlockNetworkImage(true);
                    wv.addJavascriptInterface(new OutBridge(out, done), "__veloOut");
                    wv.setWebViewClient(new WebViewClient() {
                        boolean started;

                        @Override
                        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                            return serve(app, request.getUrl().toString(), playerFile, preFile);
                        }

                        @Override
                        public void onPageFinished(WebView view, String url) {
                            if (started) {
                                return;
                            }
                            started = true;
                            view.evaluateJavascript(call, null);
                        }
                    });
                    wv.loadDataWithBaseURL(HOST, PAGE, "text/html", "utf-8", null);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "solver webview", e);
                    done.countDown();
                }
            }
        });
        try {
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                VeloLog.i(TAG, "solver timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                WebView wv = holder[0];
                if (wv != null) {
                    try {
                        wv.stopLoading();
                        wv.destroy();
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "solver destroy", e);
                    }
                }
            }
        });
        if (out[0] == null) {
            return null;
        }
        Map<String, String>[] maps = parseOutput(out[0]);
        if (maps == null) {
            VeloLog.i(TAG, "solver error: " + (out[0].length() > 300 ? out[0].substring(0, 300) : out[0]));
            return null;
        }
        if (!usePre) {
            String pre = extractPreprocessed(out[0]);
            if (pre != null) {
                savePreprocessed(preFile, pre);
            }
        }
        return maps;
    }

    /** Files of the solver page: explicit HTTP 200 OK on the private host, nothing from the network. */
    static WebResourceResponse serve(Context app, String url, File playerFile) {
        return serve(app, url, playerFile, preprocessedFile(playerFile));
    }

    static WebResourceResponse serve(Context app, String url, File playerFile, File preFile) {
        Map<String, String> hdr = Collections.singletonMap("Access-Control-Allow-Origin", "*");
        try {
            if (url.equals(HOST + "lib.js")) {
                return ok("application/javascript", hdr, app.getAssets().open("ytsolver/lib.min.js"));
            }
            if (url.equals(HOST + "core.js")) {
                return ok("application/javascript", hdr, app.getAssets().open("ytsolver/core.min.js"));
            }
            if (url.equals(HOST + "player.txt")) {
                return ok("text/plain", hdr, new FileInputStream(playerFile));
            }
            if (url.equals(HOST + "pre.txt") && preFile != null && preFile.isFile()) {
                return ok("text/plain", hdr, new FileInputStream(preFile));
            }
        } catch (IOException e) {
            VeloLog.w(TAG, "solver file " + url, e);
        }
        if (url.startsWith(HOST)) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", hdr,
                    new ByteArrayInputStream(new byte[0]));
        }
        return new WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", hdr,
                new ByteArrayInputStream(new byte[0]));
    }

    private static WebResourceResponse ok(String mime, Map<String, String> hdr, InputStream in) {
        return new WebResourceResponse(mime, "utf-8", 200, "OK", hdr, in);
    }
}
