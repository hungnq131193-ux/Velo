package com.netease.cloudmusic;

import android.content.Context;
import android.net.ConnectivityManager;

/**
 * Sharper YouTube: asks the web player for the best quality up to a cap instead of the low default the
 * mobile site picks for a phone-sized viewport. Applied once per video, so a quality the user picks by
 * hand in the player keeps winning. Data saver: on a metered network (mobile data) the cap is 720p
 * unless the user chose "highest".
 */
public final class VeloYoutubeHd {

    /** Settings choices: 0 = leave it to YouTube, otherwise the height cap in lines. */
    static final int[] CAPS = {0, 720, 1080, 4320};
    static final String[] LABELS = {"Để YouTube tự chọn", "HD 720p", "Full HD 1080p", "Cao nhất có thể"};
    static final int DEFAULT_INDEX = 2;
    static final int METERED_CAP = 720;

    private VeloYoutubeHd() {
    }

    /** Height cap to use now, or 0 to leave quality alone. */
    static int effectiveCap(int choiceIndex, boolean metered) {
        int i = Math.max(0, Math.min(CAPS.length - 1, choiceIndex));
        int cap = CAPS[i];
        if (cap == 0) {
            return 0;
        }
        if (metered && i != CAPS.length - 1) {
            return Math.min(cap, METERED_CAP);
        }
        return cap;
    }

    static boolean isMetered(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (RuntimeException e) {
            VeloLog.w("VeloYoutubeHd", "network state unavailable", e);
            return true;
        }
    }

    /** Script for a YouTube page, or "" when quality is left to YouTube. Safe to run more than once. */
    public static String pageScript(Context ctx) {
        int cap = effectiveCap(VeloConfig.getYoutubeQuality(ctx), isMetered(ctx));
        return cap <= 0 ? "" : buildScript(cap);
    }

    static String buildScript(int cap) {
        return "(function(){var W=window;"
                + "if(W.__veloHd){W.__veloHd.setCap(" + cap + ");return;}"
                + "var hd={cap:" + cap + ",done:'',tries:0};W.__veloHd=hd;"
                + "var ORDER=['highres','hd2880','hd2160','hd1440','hd1080','hd720','large','medium','small','tiny'];"
                + "var H={highres:4320,hd2880:2880,hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};"
                + "function pick(av){for(var i=0;i<ORDER.length;i++){var q=ORDER[i];if(av.indexOf(q)>=0&&H[q]<=hd.cap)return q;}return null;}"
                // the player reads this preference when it starts a video (before any API call is possible)
                + "function seed(){try{var n=Date.now(),c=Math.min(hd.cap,2160);"
                + "localStorage.setItem('yt-player-quality',JSON.stringify({data:JSON.stringify({quality:c,previousQuality:c}),"
                + "expiration:n+31536000000,creation:n}));}catch(e){}}"
                + "function player(){return document.getElementById('movie_player');}"
                + "function vid(p){try{var d=p.getVideoData&&p.getVideoData();return d&&d.video_id||location.href;}catch(e){return location.href;}}"
                + "function apply(force){try{if(W.__veloFx&&W.__veloFx.ao)return;var p=player();"
                + "if(!p||!p.getAvailableQualityLevels)return;var id=vid(p);if(!force&&hd.done===id)return;"
                + "var av=p.getAvailableQualityLevels()||[];if(!av.length)return;var q=pick(av);if(!q){hd.done=id;return;}"
                + "if(p.setPlaybackQualityRange)p.setPlaybackQualityRange(q,q);if(p.setPlaybackQuality)p.setPlaybackQuality(q);"
                + "hd.done=id;}catch(e){}}"
                + "function soon(){hd.tries=0;(function t(){apply(false);if(++hd.tries<8&&hd.done!==vid(player()||{}))setTimeout(t,700);})();}"
                + "hd.setCap=function(c){if(c!==hd.cap){hd.cap=c;hd.done='';seed();}soon();};"
                + "hd.force=function(){hd.done='';apply(true);};"
                + "seed();"
                + "document.addEventListener('loadedmetadata',function(){soon();},true);"
                + "document.addEventListener('playing',function(){apply(false);},true);"
                + "W.addEventListener('yt-navigate-finish',function(){soon();});"
                + "W.addEventListener('state-navigateend',function(){soon();});"
                + "soon();})();";
    }

    static boolean isYoutubePage(String url) {
        if (url == null) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.startsWith("https://m.youtube.com/") || u.startsWith("https://www.youtube.com/")
                || u.startsWith("https://youtube.com/") || u.startsWith("https://music.youtube.com/");
    }
}
