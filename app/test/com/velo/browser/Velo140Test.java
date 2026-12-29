package com.velo.browser;

import java.util.Arrays;

/** 1.4.0: a downloaded file keeps the name and extension the server gave it. */
public class Velo140Test {

    static final String OCTET = "application/octet-stream";
    static final byte[] ZIP = Arrays.copyOf(new byte[]{'P', 'K', 3, 4}, 64);
    static final byte[] JPG = Arrays.copyOf(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}, 64);

    public static void main(String[] args) throws Exception {
        reportedFiles();
        names();
        extensions();
        noPlatformGuess();
        System.out.println("Velo140Test OK");
    }

    /** {shown before the download, saved}. */
    static void check(String want, String url, String disposition, String type, byte[] head) {
        String shown = VeloFileDownloader.guessName(url, disposition, type);
        String saved = VeloFileDownloader.finalName(shown, url, disposition, type, head);
        assert want.equals(saved) : url + " " + disposition + " " + type + " -> " + shown + " -> " + saved;
    }

    static void reportedFiles() {
        String apkm = "com.a.video_48.3.4-20_2arch_7dpi_e4de6b3d_site.com.apkm";
        for (String type : new String[]{OCTET, "application/zip", VeloFileType.APK, null}) {
            check(apkm, "https://r2.example.com/x?sig=1", "attachment; filename=\"" + apkm + "\"", type, ZIP);
            check("manager-1.14.1-arm64-v8a.apk", "https://cdn.example.com/m/manager-1.14.1-arm64-v8a.apk", null, type, ZIP);
        }
        assert "manager-1.14.1.apk".equals(VeloFileDownloader.guessName("https://x.com/manager-1.14.1.apk", null, OCTET))
                : "the question before the download shows the same name";
    }

    static void names() {
        assert "app.apk".equals(VeloFileType.nameFor("https://x.com/dl", "attachment; filename=\"old.bin\"; filename*=UTF-8''app.apk"));
        assert "Báo cáo.docx".equals(VeloFileType.nameFor(null, "attachment;filename*=utf-8'vi'B%C3%A1o%20c%C3%A1o.docx; filename=x"));
        assert "a;b.xapk".equals(VeloFileType.nameFor(null, "inline; filename=\"a;b.xapk\""));
        assert "a\"b.zip".equals(VeloFileType.nameFor(null, "attachment; filename=\"a\\\"b.zip\""));
        assert "app.apk".equals(VeloFileType.nameFor(null, "attachment; filename=app.apk ; size=3"));
        assert "100%.pdf".equals(VeloFileType.nameFor(null, "attachment; filename=\"100%.pdf\""));
        assert "p.apk".equals(VeloFileType.nameFor(null, "attachment; filename=\"../../p.apk\"")) : "no folders";
        assert "a+b c.apks".equals(VeloFileType.nameFor("https://x.com/d/a+b%20c.apks?f=/z.bin#/q", "attachment"));
        assert VeloFileType.nameFor("https://x.com", null) == null;
        assert VeloFileType.nameFor("https://x.com/", null) == null;
        assert VeloFileType.nameFor("data:text/plain;base64,YS9i", null) == null;
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 60000; i++) longName.append("\\a");
        assert VeloFileType.nameFor(null, "attachment; filename=\"" + longName + ".zip\"") != null : "no overflow";
        assert "app.apk".equals(VeloFileDownloader.finalName("latest", "https://cdn.x/app.apk", null, OCTET, ZIP))
                : "address behind the redirect";
    }

    static void extensions() {
        for (String own : new String[]{"a.xapk", "a.apks", "a.aab", "a.jar", "a.cbz", "a.odt", "a.crx", "fw.bin", "disk.img",
                "a.zip", "a.docx", "a.mcaddon", "a.safetensors", "backup.7z.001"}) {
            check(own, "https://x.com/" + own, null, OCTET, ZIP);
            check(own, "https://x.com/dl", "attachment; filename=" + own, "application/zip", ZIP);
        }
        byte[] gz = Arrays.copyOf(new byte[]{0x1F, (byte) 0x8B, 8}, 64);
        check("a.tgz", "https://x.com/a.tgz", null, "application/gzip", gz);
        check("a.profile.mobileconfig", "https://x.com/a.profile.mobileconfig", null, "text/plain", null);
        check("index.php", "https://x.com/index.php", null, "text/plain", null);
        check("page.html", "https://x.com/page.html", null, "text/plain", null);
        check("anh.dng", "https://x.com/anh.dng", null, OCTET, Arrays.copyOf(new byte[]{'I', 'I', 42, 0}, 64));
        check("chuong.m4r", "https://x.com/chuong.m4r", null, "audio/mp4", null);
        byte[] mp4 = Velo126DownloadTypesTest.at(4, "ftypisom", "");
        check("nhac.m4a", "https://x.com/nhac.m4a", null, OCTET, mp4);
        check("quay.mov", "https://x.com/quay.mov", null, "video/mp4", mp4);
        check("nhac.ogg", "https://x.com/nhac.ogg", null, OCTET, Velo126DownloadTypesTest.at(28, "OpusHead", "OggS"));
        check("anh.cr3", "https://x.com/anh.cr3", null, OCTET, Velo126DownloadTypesTest.at(4, "ftypcrx ", ""));
        // a name without a real extension gets one
        check("download.apk", "https://x.com/download.php?id=1", null, VeloFileType.APK, ZIP);
        check("get.apk", "https://x.com/get", null, VeloFileType.APK, ZIP);
        check("com.example.app.apk", "https://x.com/com.example.app?v=1", null, VeloFileType.APK, ZIP);
        check("app-1.2.zip", "https://x.com/app-1.2", null, OCTET, ZIP);
        check("bao_cao.docx", "https://x.com/bao_cao", null,
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", ZIP);
        byte[] apk = Arrays.copyOf("PK\3\4..........................AndroidManifest.xml".getBytes(), 64);
        check("get.apk", "https://x.com/get", null, OCTET, apk);
        check("a.apkm", "https://x.com/a.apkm", null, OCTET, apk);
        check("LICENSE", "https://x.com/LICENSE", null, OCTET, null);
        // pictures still get their real type
        check("anh.jpg", "https://x.com/anh.mp4", null, "video/mp4", JPG);
        check("anh.large.jpg", "https://x.com/anh.large", null, "image/jpeg", JPG);
        assert "tep.apkm".equals(PageDownloads.dataFileName("tep.apkm", OCTET, ZIP));
    }

    static void noPlatformGuess() throws Exception {
        for (String f : new String[]{"VeloBrowserActivity", "PageDownloads", "VeloFileDownloader"}) {
            assert !Velo126DownloadTypesTest.read("app/src/com/velo/browser/" + f + ".java").contains("URLUtil.guessFileName(") : f;
        }
        for (String f : new String[]{"PageDownloads", "VeloFileDownloader", "VeloDownloadTarget", "VeloYoutubeExtractor"}) {
            String src = Velo126DownloadTypesTest.read("app/src/com/velo/browser/" + f + ".java");
            assert src.contains("storeMime(") : f + ": MediaStore adds an extension when the type is not Android's own";
        }
    }
}
