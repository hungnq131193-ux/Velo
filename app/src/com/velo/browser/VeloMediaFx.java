package com.velo.browser;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Listening tools for web audio/video (1.0.4):
 * <ul>
 * <li>sleep timer (15/30/60 min or "end of this track") that pauses playback;</li>
 * <li>playback speed for the page's media;</li>
 * <li>volume boost (125 %/150 %) through the page's own Web Audio graph, gain + limiter so loud parts do
 * not clip — applied only to media the page is allowed to route (same origin, blob/MSE or CORS), because
 * routing a cross-origin stream without CORS would turn it silent;</li>
 * <li>"audio only": hides the video picture and asks YouTube for its lowest video quality.</li>
 * </ul>
 * Nothing is injected into pages while every option is off.
 */
public final class VeloMediaFx {

    private static final String TAG = "VeloMediaFx";

    public static final int[] SLEEP_MINUTES = {0, 15, 30, 60, -1};
    public static final String[] SLEEP_LABELS = {"Tắt", "15 phút", "30 phút", "60 phút", "Hết bài này"};
    public static final float[] RATES = {0.75f, 1f, 1.25f, 1.5f, 2f};
    public static final String[] RATE_LABELS = {"0.75×", "1×", "1.25×", "1.5×", "2×"};
    public static final int[] BOOSTS = {100, 125, 150};
    public static final String[] BOOST_LABELS = {"100%", "125%", "150%"};

    /** What the browser screen offers the sheet / timer. */
    public interface Host {
        /** Runs {@code js} in the active tab; {@code cb} may be null. */
        void evalInActiveTab(String js, ValueCallback<String> cb);

        /** Runs {@code js} in every live tab of this screen. */
        void evalInAllTabs(String js);
    }

    /** Created on first use so the pure helpers stay usable off-device (unit tests). */
    private static Handler mainHandler;

    private static Handler main() {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        return mainHandler;
    }
    private static long sleepAtElapsed = 0L;
    private static long sleepAtWallMs = 0L;
    private static boolean sleepEndOfTrack = false;
    private static boolean audioOnly = false;
    private static WeakReference<Host> hostRef = new WeakReference<Host>(null);
    private static Context appCtx;

    private static final Runnable SLEEP_TICK = new Runnable() {
        @Override
        public void run() {
            if (sleepAtElapsed <= 0L) {
                return;
            }
            long left = sleepAtElapsed - SystemClock.elapsedRealtime();
            if (left > 0L) {
                // Re-check at most every 30 s: uptime-based delays stop while the device sleeps.
                main().postDelayed(this, Math.min(left, 30_000L));
                return;
            }
            sleepAtElapsed = 0L;
            sleepAtWallMs = 0L;
            pauseEverything();
            Context c = appCtx;
            if (c != null) {
                Toast.makeText(c, "Hết giờ hẹn — đã tạm dừng phát", Toast.LENGTH_SHORT).show();
            }
            VeloMediaService.refreshNotification();
        }
    };

    private VeloMediaFx() {
    }

    // ---------------------------------------------------------------- pure helpers (unit-tested)

    public static int sanitizeBoost(int pct) {
        for (int b : BOOSTS) {
            if (b == pct) {
                return pct;
            }
        }
        return 100;
    }

    /** Index of the rate chip closest to {@code rate}. */
    public static int rateIndex(float rate) {
        int best = 1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < RATES.length; i++) {
            float d = Math.abs(RATES[i] - rate);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** "còn 23 phút" style remaining text; minutes are rounded up so it never shows "còn 0 phút". */
    public static String remainingLabel(long leftMs) {
        if (leftMs <= 0L) {
            return "";
        }
        long min = (leftMs + 59_999L) / 60_000L;
        if (min >= 60) {
            long h = min / 60;
            long m = min % 60;
            return "còn " + h + " giờ" + (m > 0 ? " " + m + " phút" : "");
        }
        return "còn " + min + " phút";
    }

    /** The end-of-track timer is done when the page reports a stopped media element at its end. */
    public static boolean isTrackFinished(boolean playing, double positionSec, double durationSec) {
        return !playing && durationSec > 0 && positionSec >= durationSec - 1.5;
    }

    static String rateJs(float rate) {
        return "(function(){" + installCore() + "window.__veloFx.rate(" + rate + ");})();";
    }

    static String boostJs(int pct) {
        return "(function(){" + installCore() + "return window.__veloFx.boost(" + (sanitizeBoost(pct) / 100f) + ");})();";
    }

    static String audioOnlyJs(boolean on) {
        return "(function(){" + installCore() + "window.__veloFx.audioOnly(" + on + ");})();";
    }

    static String endStopJs(boolean on) {
        return "(function(){" + installCore() + "window.__veloFx.endStop(" + on + ");})();";
    }

    static final String PAUSE_ALL_JS = "(function(){" + installCore() + "window.__veloFx.pauseAll();})();";

    static final String CURRENT_RATE_JS = "(function(){try{var l=document.querySelectorAll('video,audio'),r=0;"
            + "for(var i=0;i<l.length;i++){if(!l[i].paused){return l[i].playbackRate||1;}if(!r)r=l[i].playbackRate||1;}"
            + "return r||1;}catch(e){return 1;}})();";

    /**
     * Installs {@code window.__veloFx} once per document. Zero innerHTML; everything is wrapped in try/catch so
     * a page that fights it only loses the feature.
     */
    static String installCore() {
        return "if(!window.__veloFx){(function(){var W=window,fx={b:1,ao:false,es:false,esUntil:0,r:0};W.__veloFx=fx;"
                + "function docs(){var o=[document];try{var f=document.getElementsByTagName('iframe');"
                + "for(var i=0;i<f.length;i++){try{var d=f[i].contentDocument;if(d)o.push(d);}catch(e){}}}catch(e){}return o;}"
                + "function medias(){var o=[],ds=docs();for(var i=0;i<ds.length;i++){try{var l=ds[i].querySelectorAll('video,audio');"
                + "for(var j=0;j<l.length;j++)o.push(l[j]);}catch(e){}}return o;}"
                // boost: only media the page may route through Web Audio (else it would play silence)
                + "function srcOf(el){var s=el.currentSrc||el.src||'';if(!s){try{var so=el.querySelector('source');s=so&&so.src||'';}catch(e){}}return s;}"
                + "function canRoute(el){if(el.srcObject)return false;var s=srcOf(el);if(!s)return false;"
                + "if(/^(blob|data):/i.test(s))return true;"
                + "try{var d=el.ownerDocument||document;if(new URL(s,d.baseURI).origin===d.location.origin)return true;}catch(e){}"
                + "return el.crossOrigin!=null;}"
                + "function setGain(el){var g=el.__veloG;if(!g)return;try{var on=fx.b>1.001;g.gain.value=on?fx.b:1;"
                + "if(on!==el.__veloLim){g.disconnect();g.connect(on?el.__veloC:el.__veloCtx.destination);el.__veloLim=on;}}catch(e){}}"
                + "function route(el){if(el.__veloG){setGain(el);return;}if(el.__veloRouting||!canRoute(el))return;"
                + "var w=(el.ownerDocument&&el.ownerDocument.defaultView)||W,AC=w.AudioContext||w.webkitAudioContext;if(!AC)return;"
                + "var ctx=w.__veloAC;try{if(!ctx){ctx=new AC();w.__veloAC=ctx;}}catch(e){return;}"
                + "el.__veloRouting=true;"
                + "function go(){el.__veloRouting=false;if(el.__veloG||ctx.state!=='running'||fx.b<=1.001)return;"
                + "try{var src=ctx.createMediaElementSource(el),g=ctx.createGain(),c=ctx.createDynamicsCompressor();"
                + "c.threshold.value=-6;c.knee.value=6;c.ratio.value=12;c.attack.value=0.003;c.release.value=0.25;"
                + "src.connect(g);c.connect(ctx.destination);el.__veloG=g;el.__veloC=c;el.__veloCtx=ctx;el.__veloLim=null;setGain(el);}catch(e){}}"
                + "if(ctx.state==='running')go();else{try{var p=ctx.resume();if(p&&p.then)p.then(go,function(){el.__veloRouting=false;});else go();}catch(e){el.__veloRouting=false;}}}"
                + "fx.boost=function(b){fx.b=+b||1;var m=medias(),ok=0,no=0;for(var i=0;i<m.length;i++){var el=m[i];"
                + "if(el.__veloG){setGain(el);ok++;}else if(fx.b>1.001){if(canRoute(el)){route(el);ok++;}else if(srcOf(el)||el.srcObject)no++;}}"
                + "return ok+','+no;};"
                // audio only: hide the picture (layout and player controls stay) + lowest YouTube quality
                + "function ytq(){try{var p=document.getElementById('movie_player');if(p&&p.setPlaybackQualityRange){"
                + "if(fx.ao)p.setPlaybackQualityRange('tiny','tiny');else if(W.__veloHd)W.__veloHd.force();else p.setPlaybackQualityRange('auto','auto');}}catch(e){}}"
                + "function aoEl(el){if(!el||el.tagName!=='VIDEO')return;try{if(fx.ao){if(!el.__veloAo){el.__veloAo=1;el.style.setProperty('opacity','0','important');}}"
                + "else if(el.__veloAo){el.__veloAo=0;el.style.removeProperty('opacity');}}catch(e){}}"
                + "fx.audioOnly=function(on){fx.ao=!!on;var m=medias();for(var i=0;i<m.length;i++)aoEl(m[i]);ytq();};"
                + "fx.rate=function(r){fx.r=+r||1;fx.ru=W.location.href;var m=medias();for(var i=0;i<m.length;i++){try{m[i].playbackRate=fx.r;}catch(e){}}};"
                + "function pauseEl(el){try{if(W.__veloMediaCmd)W.__veloMediaCmd('pause',0);}catch(e){}try{if(!el.paused)el.pause();}catch(e){}}"
                + "fx.pauseAll=function(){fx.es=false;var m=medias();try{if(W.__veloMediaCmd)W.__veloMediaCmd('pause',0);}catch(e){}"
                + "for(var i=0;i<m.length;i++){try{if(!m[i].paused)m[i].pause();}catch(e){}}};"
                + "fx.endStop=function(on){fx.es=!!on;if(!on)fx.esUntil=0;};"
                + "function onPlay(e){var t=e&&e.target;if(!t||(t.tagName!=='VIDEO'&&t.tagName!=='AUDIO'))return;"
                + "if(Date.now()<fx.esUntil){pauseEl(t);return;}"
                + "if(fx.b>1.001||t.__veloG)route(t);if(fx.ao)aoEl(t);"
                // 1.1.7: a chosen speed belongs to the video page it was picked on; a new video (next Short,
                // next page of a single-page site) starts at its own speed instead of inheriting it
                + "if(fx.r&&fx.ru!==W.location.href){fx.r=0;}"
                + "if(fx.r&&Math.abs((t.playbackRate||1)-fx.r)>0.01){try{t.playbackRate=fx.r;}catch(er){}}}"
                + "function onEnded(e){var t=e&&e.target;if(!t||(t.tagName!=='VIDEO'&&t.tagName!=='AUDIO'))return;"
                + "if(fx.es){fx.es=false;fx.esUntil=Date.now()+20000;}}"
                + "document.addEventListener('playing',onPlay,true);document.addEventListener('play',onPlay,true);"
                + "document.addEventListener('ended',onEnded,true);"
                + "try{var _pl=HTMLMediaElement.prototype.play;HTMLMediaElement.prototype.play=function(){"
                + "var t=this;if(!t.isConnected){if(Date.now()<fx.esUntil){return Promise.reject(new DOMException('Velo sleep timer','NotAllowedError'));}"
                + "if(!t.__veloFxB){t.__veloFxB=1;t.addEventListener('playing',onPlay);t.addEventListener('ended',onEnded);}}"
                + "return _pl.apply(t,arguments);};}catch(e){}"
                + "})();}";
    }

    // ---------------------------------------------------------------- state

    public static void attachHost(Context ctx, Host host) {
        appCtx = ctx.getApplicationContext();
        hostRef = new WeakReference<Host>(host);
    }

    public static boolean isAudioOnly() {
        return audioOnly;
    }

    public static boolean isEndOfTrackArmed() {
        return sleepEndOfTrack;
    }

    public static long sleepLeftMs() {
        return sleepAtElapsed > 0L ? Math.max(0L, sleepAtElapsed - SystemClock.elapsedRealtime()) : 0L;
    }

    /** Short text for the media notification, or null when no timer runs. */
    public static String notificationLabel() {
        if (sleepAtElapsed > 0L && sleepAtWallMs > 0L) {
            return "Hẹn giờ tắt lúc " + new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(sleepAtWallMs));
        }
        if (sleepEndOfTrack) {
            return "Tắt khi hết bài này";
        }
        return null;
    }

    /** Script for a freshly loaded document, or "" when nothing is switched on. */
    public static String pageScript(Context ctx) {
        int boost = VeloConfig.getMediaBoostPercent(ctx);
        if (boost <= 100 && !audioOnly) {
            return "";
        }
        StringBuilder sb = new StringBuilder("(function(){").append(installCore());
        if (boost > 100) {
            sb.append("window.__veloFx.boost(").append(boost / 100f).append(");");
        }
        if (audioOnly) {
            sb.append("window.__veloFx.audioOnly(true);");
        }
        return sb.append("})();").toString();
    }

    public static void setSleepMinutes(Context ctx, int minutes) {
        appCtx = ctx.getApplicationContext();
        main().removeCallbacks(SLEEP_TICK);
        sleepAtElapsed = 0L;
        sleepAtWallMs = 0L;
        boolean wasEnd = sleepEndOfTrack;
        sleepEndOfTrack = false;
        if (minutes > 0) {
            sleepAtElapsed = SystemClock.elapsedRealtime() + minutes * 60_000L;
            sleepAtWallMs = System.currentTimeMillis() + minutes * 60_000L;
            main().postDelayed(SLEEP_TICK, Math.min(minutes * 60_000L, 30_000L));
        } else if (minutes < 0) {
            sleepEndOfTrack = true;
        }
        if (sleepEndOfTrack != wasEnd) {
            String js = endStopJs(sleepEndOfTrack);
            Host h = hostRef.get();
            if (h != null) {
                h.evalInAllTabs(js);
            }
            VeloMediaService.evalInSession(js);
        }
        VeloMediaService.refreshNotification();
    }

    /** Called with each media report of the session tab (main process). */
    static void onMediaInfo(VeloMediaService.Info info) {
        if (sleepEndOfTrack && info != null && isTrackFinished(info.playing, info.positionSec, info.durationSec)) {
            sleepEndOfTrack = false;
        }
    }

    static void pauseEverything() {
        sleepEndOfTrack = false;
        VeloMediaService.evalInSession(PAUSE_ALL_JS);
        Host h = hostRef.get();
        if (h != null) {
            h.evalInAllTabs(PAUSE_ALL_JS);
        }
    }

    // ---------------------------------------------------------------- sheet

    public static void showSheet(final Activity act, final boolean incognito, final Host host) {
        if (act == null || host == null) {
            return;
        }
        attachHost(act, host);
        final boolean[] shown = {false};
        // a busy or frozen page must not keep the sheet from opening
        main().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!shown[0] && !act.isFinishing()) {
                    shown[0] = true;
                    buildSheet(act, incognito, host, 1f);
                }
            }
        }, 700L);
        host.evalInActiveTab(CURRENT_RATE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (shown[0]) {
                    return;
                }
                shown[0] = true;
                float rate = 1f;
                try {
                    if (value != null && !"null".equals(value)) {
                        rate = Float.parseFloat(value.replace("\"", ""));
                    }
                } catch (NumberFormatException e) {
                    rate = 1f;
                }
                if (!act.isFinishing()) {
                    buildSheet(act, incognito, host, rate);
                }
            }
        });
    }

    private static void buildSheet(final Activity act, final boolean incognito, final Host host, float rate) {
        final VeloSheet sheet = new VeloSheet(act, incognito);
        sheet.title("Âm thanh & phát nhạc", "Áp dụng cho nhạc/video đang phát trên trang web");
        LinearLayout body = sheet.body();

        // 1.2.1: XDPER 10-band DSP Studio card right at the top of Listening Tools
        boolean dark = VeloTheme.isDark(act, incognito);
        LinearLayout dspCard = new LinearLayout(act);
        dspCard.setOrientation(LinearLayout.HORIZONTAL);
        dspCard.setGravity(Gravity.CENTER_VERTICAL);
        dspCard.setPadding(VeloTheme.dp(act, 12), VeloTheme.dp(act, 11),
                VeloTheme.dp(act, 12), VeloTheme.dp(act, 11));
        dspCard.setBackground(VeloTheme.rounded(act,
                dark ? 0xFF141829 : VeloTheme.surface(act, incognito),
                14f, 1, VeloAudioDsp.isEnabled(act) ? 0x6600D4C8 : VeloTheme.divider(act, incognito)));
        android.widget.ImageView dspIc = new android.widget.ImageView(act);
        dspIc.setImageDrawable(VeloIcons.stroke(act, VeloIcons.EQ, 20,
                VeloAudioDsp.isEnabled(act) ? 0xFF00D4C8 : VeloTheme.accent(act, incognito)));
        LinearLayout.LayoutParams dicLp = new LinearLayout.LayoutParams(
                VeloTheme.dp(act, 24), VeloTheme.dp(act, 24));
        dicLp.rightMargin = VeloTheme.dp(act, 12);
        dspCard.addView(dspIc, dicLp);

        LinearLayout dspCol = new LinearLayout(act);
        dspCol.setOrientation(LinearLayout.VERTICAL);
        dspCol.addView(VeloTheme.text(act, "Chỉnh âm XDPER DSP (10 dải & Vòm 3D)", 14.5f,
                VeloTheme.textPrimary(act, incognito), true));
        final TextView dspSub = VeloTheme.text(act, VeloAudioDsp.summaryLine(act), 12f,
                VeloAudioDsp.isEnabled(act) ? 0xFF00D4C8 : VeloTheme.textSecondary(act, incognito), false);
        dspSub.setPadding(0, VeloTheme.dp(act, 2), 0, 0);
        dspCol.addView(dspSub);
        dspCard.addView(dspCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dspCard.addView(VeloTheme.text(act, "Mở \u203A", 13.5f, VeloTheme.accent(act, incognito), true));
        dspCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sheet.dismiss();
                VeloAudioDspSheet.show(act, incognito, null);
            }
        });
        body.addView(dspCard);

        // sleep timer
        body.addView(sectionLabel(act, incognito, "Hẹn giờ tắt nhạc"));
        final TextView status = VeloTheme.text(act, "", 12.5f, VeloTheme.textSecondary(act, incognito), false);
        status.setPadding(VeloTheme.dp(act, 4), VeloTheme.dp(act, 2), 0, VeloTheme.dp(act, 2));
        final ChipRow sleepRow = new ChipRow(act, incognito, SLEEP_LABELS, currentSleepIndex(), new ChipRow.OnPick() {
            @Override
            public void onPick(int i) {
                setSleepMinutes(act, SLEEP_MINUTES[i]);
                updateSleepStatus(status);
            }
        });
        body.addView(sleepRow.view);
        updateSleepStatus(status);
        body.addView(status);

        // playback rate
        body.addView(sectionLabel(act, incognito, "Tốc độ phát"));
        body.addView(new ChipRow(act, incognito, RATE_LABELS, rateIndex(rate), new ChipRow.OnPick() {
            @Override
            public void onPick(int i) {
                host.evalInActiveTab(rateJs(RATES[i]), null);
            }
        }).view);

        // boost
        body.addView(sectionLabel(act, incognito, "Khuếch đại âm lượng"));
        int boost = VeloConfig.getMediaBoostPercent(act);
        int bi = 0;
        for (int i = 0; i < BOOSTS.length; i++) {
            if (BOOSTS[i] == boost) {
                bi = i;
            }
        }
        body.addView(new ChipRow(act, incognito, BOOST_LABELS, bi, new ChipRow.OnPick() {
            @Override
            public void onPick(int i) {
                final int pct = BOOSTS[i];
                VeloConfig.setMediaBoostPercent(act, pct);
                host.evalInAllTabs(boostJs(pct));
                host.evalInActiveTab(boostJs(pct), new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if (pct > 100 && v != null && v.contains(",")) {
                            String[] p = v.replace("\"", "").split(",");
                            if (p.length == 2 && "0".equals(p[0].trim()) && !"0".equals(p[1].trim())) {
                                Toast.makeText(act, "Trang này không cho phép khuếch đại âm thanh",
                                        Toast.LENGTH_SHORT).show();
                            }
                        }
                    }
                });
            }
        }).view);
        TextView boostNote = VeloTheme.text(act, "Có hiệu lực từ lần phát tiếp theo nếu trang chưa phát.",
                12f, VeloTheme.textSecondary(act, incognito), false);
        boostNote.setPadding(VeloTheme.dp(act, 4), VeloTheme.dp(act, 2), 0, 0);
        body.addView(boostNote);

        // audio only
        body.addView(toggleRow(act, incognito, "Chỉ nghe tiếng (ẩn hình video)", audioOnly, new Runnable() {
            @Override
            public void run() {
                audioOnly = !audioOnly;
                host.evalInAllTabs(audioOnlyJs(audioOnly));
            }
        }));
        sheet.show();
    }

    private static int currentSleepIndex() {
        if (sleepEndOfTrack) {
            return SLEEP_MINUTES.length - 1;
        }
        return sleepAtElapsed > 0L ? -1 : 0;
    }

    private static void updateSleepStatus(TextView status) {
        long left = sleepLeftMs();
        if (left > 0L) {
            status.setText("Sẽ tạm dừng lúc " + new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(sleepAtWallMs))
                    + " (" + remainingLabel(left) + ")");
            status.setVisibility(View.VISIBLE);
        } else if (sleepEndOfTrack) {
            status.setText("Sẽ tạm dừng khi bài/video đang phát kết thúc");
            status.setVisibility(View.VISIBLE);
        } else {
            status.setText("");
            status.setVisibility(View.GONE);
        }
    }

    private static TextView sectionLabel(Context ctx, boolean incognito, String text) {
        TextView t = VeloTheme.text(ctx, text, 13.5f, VeloTheme.textPrimary(ctx, incognito), true);
        t.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 12), 0, VeloTheme.dp(ctx, 6));
        return t;
    }

    private static View toggleRow(final Context ctx, final boolean incognito, String label, boolean on,
                                  final Runnable onToggle) {
        final boolean dark = VeloTheme.isDark(ctx, incognito);
        final LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 48));
        row.setPadding(VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 4), VeloTheme.dp(ctx, 4));
        TextView tv = VeloTheme.text(ctx, label, 14.5f, VeloTheme.textPrimary(ctx, incognito), false);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final int accent = VeloTheme.accent(ctx, incognito);
        final int off = dark ? 0xFF3A3D45 : 0xFFD5D8E0;
        final boolean[] state = {on};
        final View[] sw = {VeloTheme.toggle(ctx, on, accent, off)};
        row.addView(sw[0]);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                state[0] = !state[0];
                row.removeView(sw[0]);
                sw[0] = VeloTheme.toggle(ctx, state[0], accent, off);
                row.addView(sw[0]);
                onToggle.run();
            }
        });
        return row;
    }

    /** Single-choice chip strip (scrolls sideways on narrow screens). */
    static final class ChipRow {
        interface OnPick {
            void onPick(int index);
        }

        final HorizontalScrollView view;
        private final TextView[] chips;
        private final Context ctx;
        private final boolean incognito;

        ChipRow(Context ctx, boolean incognito, String[] labels, int selected, final OnPick onPick) {
            this.ctx = ctx;
            this.incognito = incognito;
            view = new HorizontalScrollView(ctx);
            view.setHorizontalScrollBarEnabled(false);
            LinearLayout strip = new LinearLayout(ctx);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            chips = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView c = VeloTheme.text(ctx, labels[i], 13.5f, 0, true);
                c.setGravity(Gravity.CENTER);
                c.setPadding(VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 8), VeloTheme.dp(ctx, 14), VeloTheme.dp(ctx, 8));
                c.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        select(idx);
                        onPick.onPick(idx);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, VeloTheme.dp(ctx, 38));
                lp.rightMargin = VeloTheme.dp(ctx, 8);
                strip.addView(c, lp);
                chips[i] = c;
            }
            view.addView(strip);
            select(selected);
        }

        void select(int sel) {
            boolean dark = VeloTheme.isDark(ctx, incognito);
            int accent = VeloTheme.accent(ctx, incognito);
            for (int i = 0; i < chips.length; i++) {
                boolean on = i == sel;
                chips[i].setTextColor(on ? (dark ? 0xFF0B1A33 : 0xFFFFFFFF) : VeloTheme.textPrimary(ctx, incognito));
                chips[i].setBackground(on ? VeloTheme.rounded(ctx, accent, 19f, 0, 0)
                        : VeloTheme.rounded(ctx, VeloTheme.surface(ctx, incognito), 19f, 1, VeloTheme.divider(ctx, incognito)));
            }
        }
    }
}
