package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 1.2.6: every download is saved with the format it really has (images were saved as .mp4). */
public class Velo126DownloadTypesTest {

    public static void main(String[] args) throws Exception {
        sniffsFormats();
        fixesNames();
        fileDownloaderUsesResponse();
        blobAndDataNames();
        imageMenuSkipsVideoDownloader();
        videoPathsCheckBytes();
        System.out.println("Velo126DownloadTypesTest OK");
    }

    static byte[] b(int... v) {
        byte[] out = new byte[Math.max(v.length, 16)];
        for (int i = 0; i < v.length; i++) out[i] = (byte) v[i];
        return out;
    }

    static byte[] s(String head, int pad) {
        byte[] h = head.getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = new byte[h.length + pad];
        System.arraycopy(h, 0, out, 0, h.length);
        return out;
    }

    static byte[] at(int off, String text, String prefix) {
        byte[] out = new byte[64];
        byte[] p = prefix.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(p, 0, out, 0, p.length);
        byte[] t = text.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(t, 0, out, off, t.length);
        return out;
    }

    static String sn(byte[] x) {
        return VeloFileType.sniff(x, x.length);
    }

    static void sniffsFormats() {
        assert "image/jpeg".equals(sn(b(0xFF, 0xD8, 0xFF, 0xE0)));
        assert "image/png".equals(sn(b(0x89, 'P', 'N', 'G', 0x0D, 0x0A)));
        assert "image/gif".equals(sn(s("GIF89a", 10)));
        assert "image/webp".equals(sn(at(8, "WEBPVP8 ", "RIFF")));
        assert "audio/wav".equals(sn(at(8, "WAVEfmt ", "RIFF")));
        assert "image/avif".equals(sn(at(4, "ftypavif", "")));
        assert "image/heic".equals(sn(at(4, "ftypheic", "")));
        assert "video/mp4".equals(sn(at(4, "ftypisom", "")));
        assert "audio/mp4".equals(sn(at(4, "ftypM4A ", "")));
        assert "video/quicktime".equals(sn(at(4, "ftypqt  ", "")));
        assert "video/webm".equals(sn(at(24, "webm", "\u001aEß£")));
        assert "video/x-matroska".equals(sn(at(24, "matroska", "\u001aEß£")));
        assert "audio/mpeg".equals(sn(s("ID3\u0004", 10)));
        assert "audio/mpeg".equals(sn(b(0xFF, 0xFB, 0x90, 0x64)));
        assert "audio/aac".equals(sn(b(0xFF, 0xF1, 0x50, 0x80)));
        assert "audio/opus".equals(sn(at(28, "OpusHead", "OggS")));
        assert "audio/flac".equals(sn(s("fLaC", 10)));
        assert "application/pdf".equals(sn(s("%PDF-1.7", 10)));
        assert "application/zip".equals(sn(b('P', 'K', 3, 4)));
        assert "image/svg+xml".equals(sn(s("<?xml version=\"1.0\"?><svg xmlns=", 4)));
        assert "text/html".equals(sn(s("<!DOCTYPE html><html>", 4)));
        assert sn(s("hello world", 4)) == null;
    }

    static void fixesNames() {
        // the reported bug: a picture named like a video
        assert "velo_image.jpg".equals(VeloFileType.fixName("velo_image.mp4", null, "image/jpeg"));
        assert "photo.png".equals(VeloFileType.fixName("photo.jpg", null, "image/png"));
        assert "anh.webp".equals(VeloFileType.fixName("anh.bin", "image/webp", null));
        assert "images.jpg".equals(VeloFileType.fixName("images", "image/jpeg; charset=binary", null));
        assert "a.jpeg".equals(VeloFileType.fixName("a.jpeg", "image/jpeg", "image/jpeg")) : "same format kept";
        assert "song.mp3".equals(VeloFileType.fixName("song.mp4", null, "audio/mpeg"));
        assert "clip.webm".equals(VeloFileType.fixName("clip.m4a", null, "video/webm"));
        assert "doc.pdf".equals(VeloFileType.fixName("doc.php", "application/pdf", null));
        // zip containers and text keep their own extension
        assert "app.apk".equals(VeloFileType.fixName("app.apk", null, "application/zip"));
        assert "bang.xlsx".equals(VeloFileType.fixName("bang.xlsx", "application/zip", "application/zip"));
        assert "subs.srt".equals(VeloFileType.fixName("subs.srt", "text/plain", null));
        assert "file.pdf".equals(VeloFileType.fixName("file.pdf", "text/html", "text/html")) : "error page";
        assert "data.csv".equals(VeloFileType.fixName("data.csv", "text/plain", null));
        assert "x.zip".equals(VeloFileType.fixName("x.zip", "application/octet-stream", null));
        assert "p.12345.jpg".equals(VeloFileType.fixName("p.12345", "image/jpeg", null));
        assert "velo_download.png".equals(VeloFileType.fixName("", null, "image/png"));
        assert "image/png".equals(VeloFileType.mimeForName("A.PNG"));
        assert ".jpg".equals(VeloFileType.extForMime("image/pjpeg"));
        assert VeloFileType.cleanMime("application/octet-stream") == null;
    }

    static void fileDownloaderUsesResponse() throws Exception {
        assert "pic.jpg".equals(VeloFileDownloader.finalName("pic.bin", "https://x/pic", null, "image/jpeg", null));
        assert "pic.png".equals(VeloFileDownloader.finalName("pic.bin", "https://x/pic",
                null, "application/octet-stream", b(0x89, 'P', 'N', 'G')));
        assert "image/png".equals(VeloFileDownloader.pickMime("video/mp4", null, "pic.png")) : "name decides MIME";
        String src = read("app/src/com/velo/browser/VeloFileDownloader.java");
        assert src.contains("peek(body, 1024)") && src.contains("Content-Disposition");
        assert src.contains("updateDownloadCompletion(ts, guessedName, r.name,");
        assert src.indexOf("finalName(fileName") < src.indexOf("MediaStore.Downloads.DISPLAY_NAME, fileName")
                : "real name known before the file is created";
    }

    static void blobAndDataNames() {
        assert "velo_x.png".equals(PageDownloads.dataFileName("velo_x.bin", "application/octet-stream",
                b(0x89, 'P', 'N', 'G'))) : "no .bin.png";
        assert "export.csv".equals(PageDownloads.dataFileName("export.csv", "text/csv", s("a,b", 2)));
        assert "a.jpg".equals(PageDownloads.dataFileName("a", "image/jpeg", s("??", 2)));
        assert "note.txt".equals(PageDownloads.dataFileName("note", "text/plain", s("hi", 2)));
    }

    static void imageMenuSkipsVideoDownloader() throws Exception {
        String sheets = read("app/src/com/velo/browser/VeloSheets.java");
        String menu = between(sheets, "\"Tải hình ảnh xuống\"", "\"Chia sẻ liên kết\"");
        assert !menu.contains("triggerDownload") : "image went through the video downloader (.mp4)";
        assert menu.contains("downloadImage(act, extra, incognito)");
        String act = Velo113FeaturesTest.browserSrc();
        assert act.contains("void downloadImageFromPage(String imageUrl)");
        assert between(act, "void downloadImageFromPage", "/** Saves a data: URL").contains("pageDownloads().start(");
    }

    static void videoPathsCheckBytes() throws Exception {
        String yt = read("app/src/com/velo/browser/VeloYoutubeExtractor.java");
        int n = 0;
        for (int i = yt.indexOf("VeloFileType.fixNameForFile("); i >= 0; i = yt.indexOf("VeloFileType.fixNameForFile(", i + 1)) n++;
        assert n == 1 : "YouTube saves check the bytes (page videos: finalName in VeloFileDownloader), found " + n;
        assert !yt.contains("lower.endsWith(\".webm\") ? \"video/webm\"");
        assert VeloVideoSniffer.suggestFileName("https://cdn.x/a/song.mp3?t=1", null).endsWith(".mp3");
        assert VeloVideoSniffer.suggestFileName("https://cdn.x/a/b.webp", "Anh dep").endsWith(".webp");
        assert VeloVideoSniffer.suggestFileName("https://cdn.x/v/clip.mp4", null).endsWith(".mp4");
    }

    static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.exists()) {
            f = new File(path.replaceFirst("^app/", ""));
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String between(String s, String from, String to) {
        int a = s.indexOf(from);
        assert a >= 0 : "missing " + from;
        int b = s.indexOf(to, a + from.length());
        assert b > a : "missing " + to;
        return s.substring(a, b);
    }
}
