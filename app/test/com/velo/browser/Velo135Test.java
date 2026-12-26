package com.velo.browser;

/** 1.3.5: downloads report honestly up to the end, and nothing stays behind after a failure. */
public class Velo135Test {

    public static void main(String[] args) throws Exception {
        finishedNoticeIsNeverDropped();
        noFrozenPercentage();
        oneGatePerDownload();
        taskIdsSurviveRestart();
        disguisedPlaylist();
        savingFailsLoudly();
        incognitoList();
        leftovers();
        System.out.println("Velo135Test OK");
    }

    /**
     * Android (NotificationManagerService + RateEstimator) drops an update of a notification already shown when
     * the app posts more than 5 a second. Two downloads reporting every 400 ms reach that rate.
     */
    static boolean dropped(int streams, boolean newKey) {
        double gap = 1000.0;
        long last = -1;
        long t = 0;
        for (; t < 20_000; t += 400 / streams) {
            if (last >= 0) gap = 0.8 * gap + 0.2 * Math.max((t - last) / 1000.0, 0.0005);
            last = t;
        }
        double next = 0.8 * gap + 0.2 * 0.05;
        return !newKey && 1.0 / next > 5.0;
    }

    static void finishedNoticeIsNeverDropped() throws Exception {
        assert dropped(2, false) : "the bug: the result as an update of the progress notification is lost";
        assert !dropped(2, true);
        String s = Velo113FeaturesTest.src("VeloDownloadNotifier.java");
        String fin = Velo113FeaturesTest.body(s, s.indexOf("void postResult("));
        assert fin.contains("cancel(notifId)") && fin.contains("notify(TAG_RESULT, notifId");
        for (String m : new String[]{"void notifyCompleted(", "void notifyFailed("}) {
            String b = Velo113FeaturesTest.body(s, s.indexOf(m));
            assert b.contains("postResult(") && !b.contains("nm.notify(") : m;
        }
    }

    static void noFrozenPercentage() throws Exception {
        assert !VeloDownloadNotifier.shouldEmitProgressUpdate(1000L, 1050L, 96, 97)
                : "forcing 97 out and holding back 98 and 99 made 97 the last number seen";
        assert VeloDownloadNotifier.shouldEmitProgressUpdate(1000L, 1050L, 98, 99);
        assert VeloYoutubeExtractor.percentOf(970L, 1000L) == 97 && VeloYoutubeExtractor.percentOf(1000L, 1000L) == 99;
        assert VeloYoutubeExtractor.percentOf(5L, -1L) == -1;
        String yt = Velo113FeaturesTest.src("VeloYoutubeExtractor.java");
        assert !yt.contains("completedSegments = 97") && !yt.contains("(overallCur * 96L)");
        assert yt.contains("\"Đang ghép hình và tiếng\"") : "merging is a stage with its own name, not a number";
        String list = Velo113FeaturesTest.src("VeloDownloadsActivity.java");
        assert list.contains("hs.stage") && !list.contains("Đang ghép video ");
    }

    static void oneGatePerDownload() throws Exception {
        String yt = Velo113FeaturesTest.src("VeloYoutubeExtractor.java");
        String b = Velo113FeaturesTest.body(yt, yt.indexOf("void executeYoutubeDownload("));
        assert b.split("new ProgressGate\\(").length == 2 : "picture and sound share one gate";
        String fail = b.substring(b.indexOf("YouTube download/mux failed"));
        assert fail.indexOf("gate.stop()") > 0 && fail.indexOf("gate.stop()") < fail.indexOf("notifyFailed(")
                : "the other stream must not bring the progress bar back";
        VeloYoutubeExtractor.ProgressGate g = new VeloYoutubeExtractor.ProgressGate();
        g.stop();
        boolean ended = false;
        try {
            g.onBytesAdded(1L, 2L, null, 1, "x", new VeloHlsDownloader.TaskStatus(), "", false);
        } catch (java.io.IOException e) {
            ended = true;
        }
        assert ended;
    }

    static void taskIdsSurviveRestart() {
        long id = VeloHlsDownloader.allocateCustomTaskId();
        assert VeloHlsDownloader.isHlsTaskId(id);
        assert id < -1_700_000_000_000L : "a saved row of an earlier run must not match a new download: " + id;
        assert VeloDownloadNotifier.notifIdForTask(id) != VeloDownloadNotifier.notifIdForTask(
                VeloHlsDownloader.allocateCustomTaskId());
    }

    static void disguisedPlaylist() throws Exception {
        String f = Velo113FeaturesTest.src("VeloFileDownloader.java");
        int at = f.indexOf("catch (PlaylistException");
        String c = f.substring(at, f.indexOf("catch (IOException", at));
        String forget = Velo113FeaturesTest.src("VeloHlsDownloader.java");
        forget = Velo113FeaturesTest.body(forget, forget.indexOf("static void forget("));
        assert c.contains("forget(") && forget.contains("cancelProgress(") && forget.contains("deleteDownloadItem(");
        assert c.indexOf("ui.post(") > 0 && c.indexOf("ui.post(") < c.indexOf("startDownload(")
                : "startDownload shows a toast: main thread only";
    }

    static void savingFailsLoudly() throws Exception {
        String yt = Velo113FeaturesTest.src("VeloYoutubeExtractor.java");
        String save = Velo113FeaturesTest.body(yt, yt.indexOf("static String saveFileToDownloads("));
        assert save.contains("out == null") && save.contains("delete(mediaUri");
        String page = Velo113FeaturesTest.src("PageDownloads.java");
        assert page.contains("os == null") && page.contains("delete(outUri");
        String f = Velo113FeaturesTest.src("VeloFileDownloader.java");
        assert f.contains("exactTotal > 0L && written < exactTotal") : "the page's size hint is no proof of a cut";
    }

    static void incognitoList() throws Exception {
        assert VeloDownloadsActivity.screenFor(true) == VeloIncognitoDownloadsActivity.class;
        assert VeloDownloadsActivity.screenFor(false) == VeloDownloadsActivity.class;
        String m = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("app/AndroidManifest.xml")), "UTF-8");
        int at = m.indexOf("VeloIncognitoDownloadsActivity");
        assert at > 0 && m.substring(at, m.indexOf("/>", at)).contains(":incognito");
    }

    static void leftovers() {
        long h = 3_600_000L;
        assert VeloCacheJanitor.isStaleTemp("hls_v_1.bin", 7 * h) && VeloCacheJanitor.isStaleTemp("hls_mux_1.mp4", 7 * h);
        assert !VeloCacheJanitor.isStaleTemp("hls_v_1.bin", h / 2);
        StringBuilder b = new StringBuilder("#EXTM3U\n");
        for (int i = 0; i < 3600; i++) b.append("#EXTINF:2,\ns").append(i).append(".ts\n");
        assert VeloHlsDownloader.parseMediaPlaylist("https://a.example/x.m3u8", b.toString()).segments.size() == 3600
                : "two hours in 2-second pieces were cut at 80 minutes";
    }
}
