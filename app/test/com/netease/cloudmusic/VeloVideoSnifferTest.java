package com.netease.cloudmusic;

public class VeloVideoSnifferTest {

    public static void main(String[] args) {
        VeloVideoSniffer sniffer = new VeloVideoSniffer();
        String page1 = "https://phimexample.net/xem-phim-tap-1";

        sniffer.onResourceRequest("https://phimexample.net/app.bundle.js", page1);
        sniffer.onResourceRequest("https://phimexample.net/poster.webp?v=1", page1);
        assert sniffer.resolveBestUrl(page1, "blob:https://phimexample.net/1234") == null;

        String hlsMaster = "https://cdn.streamfast.io/hls/movie1080/master.m3u8?token=abc&exp=999";
        sniffer.onResourceRequest(hlsMaster, page1);
        assert hlsMaster.equals(sniffer.resolveBestUrl(page1, "blob:https://phimexample.net/1234"));

        sniffer.onResourceRequest("https://cdn.streamfast.io/hls/movie1080/seg_0001.ts", page1);
        sniffer.onResourceRequest("https://cdn.streamfast.io/hls/movie1080/chunk_02.m4s", page1);
        assert hlsMaster.equals(sniffer.resolveBestUrl(page1, ""));

        String directMp4 = "https://storage.example.org/videos/clip_720p.mp4?sig=xyz";
        assert directMp4.equals(sniffer.resolveBestUrl(page1, directMp4));

        // Cross-tab / cross-site MSE page (e.g. YouTube blob:) MUST NOT inherit page1's sniffed HLS/MP4 stream!
        String msePage2 = "https://m.youtube.com/watch?v=dQw4w9WgXcQ";
        assert sniffer.resolveBestUrl(msePage2, "blob:https://m.youtube.com/998877") == null
                : "MSE page without its own direct stream must not inherit another page's sniffed stream";

        assert VeloVideoSniffer.suggestFileName(hlsMaster, "Tap 1 Full HD").endsWith(".m3u8");
        assert VeloVideoSniffer.suggestFileName(directMp4, null).endsWith(".mp4");

        System.out.println("ALL_VIDEO_SNIFFER_TESTS_PASSED");
    }
}
