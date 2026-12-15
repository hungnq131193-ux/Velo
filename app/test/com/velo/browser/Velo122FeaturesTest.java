package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 1.2.2: Gemini API keys in Google's new "AQ." Auth key format (AI Studio no longer issues "AIza" keys). */
public class Velo122FeaturesTest {

    public static void main(String[] args) throws Exception {
        authKeyFormat();
        findKeyInCopiedText();
        maskedKeyRejected();
        keyTransport();
        friendlyErrors();
        System.out.println("Velo122FeaturesTest OK");
    }

    static final String AQ = "AQ." + "Ab8RN6Lx_q2-ZpT0vWcD9kYbHs3MfGa7JeUi1Ro4NnPl5Xy.Qw";
    static final String AIZA = "AIzaSy" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q";

    static void authKeyFormat() {
        assert AQ.length() == 53 : AQ.length();
        assert VeloGemini.looksLikeKey(AQ);
        assert VeloGemini.looksLikeKey("  " + AQ + "\n") : "surrounding spaces are trimmed";
        assert VeloGemini.isAuthKey(AQ) && !VeloGemini.isAuthKey(AIZA);
        assert VeloGemini.looksLikeKey(AIZA) : "legacy keys still accepted";
        assert !VeloGemini.looksLikeKey("AQ.short");
        assert !VeloGemini.looksLikeKey(AQ + "!") : "only URL-safe characters and dots";
        assert !VeloGemini.looksLikeKey(AQ.replace("Xy.", "Xy..")) : "no empty dot sections";
        assert !VeloGemini.looksLikeKey(AQ + ".") : "no trailing dot";
        assert !VeloGemini.looksLikeKey("aq." + AQ.substring(3)) : "prefix is case sensitive";
    }

    static void findKeyInCopiedText() {
        assert AQ.equals(VeloGemini.findKey(AQ));
        assert AQ.equals(VeloGemini.findKey("API key\n  " + AQ + "  copied"));
        assert AQ.equals(VeloGemini.findKey("Key của bạn: " + AQ + ".")) : "sentence full stop is not part of the key";
        assert AQ.equals(VeloGemini.findKey("key=\"" + AQ + "\""));
        assert AIZA.equals(VeloGemini.findKey("old " + AIZA + " key"));
        assert AQ.equals(VeloGemini.findKey("AQ.x " + AQ)) : "skips a short false start";
        assert VeloGemini.findKey("xAQ." + AQ.substring(3)) == null : "must start at a word boundary";
        assert VeloGemini.findKey("no key AQ.Ab8RN6... here") == null;
    }

    static void maskedKeyRejected() {
        assert VeloGemini.looksLikeMaskedKey("AQ.Ab8RN6...");
        assert VeloGemini.looksLikeMaskedKey("AQ.Ab8RN6…");
        assert !VeloGemini.looksLikeMaskedKey(AQ);
        assert !VeloGemini.looksLikeMaskedKey(null);
    }

    static void keyTransport() throws Exception {
        String u = VeloGemini.withKeyParam(VeloGemini.BASE + "models?pageSize=200", AQ);
        assert u.endsWith("models?pageSize=200&key=" + AQ) : u;
        assert VeloGemini.withKeyParam("https://x/m:gen", "a b").endsWith("?key=a+b");
        String g = src("VeloGemini.java");
        String t = src("VeloGeminiTts.java");
        assert !t.contains("x-goog-api-key") && t.contains("VeloGemini.connect(") : "TTS uses the shared key transport";
        int header = g.indexOf("setRequestProperty(\"x-goog-api-key\"");
        assert header > 0 && g.indexOf("setRequestProperty(\"x-goog-api-key\"", header + 1) < 0
                : "exactly one place sets the key header";
        assert !g.contains("Bearer") : "never send the key twice / as OAuth bearer (\"Multiple authentication credentials\")";
    }

    static void friendlyErrors() {
        String unsupported = "{\"error\":{\"code\":401,\"status\":\"UNAUTHENTICATED\",\"message\":\"Request had invalid "
                + "authentication credentials.\",\"details\":[{\"reason\":\"ACCESS_TOKEN_TYPE_UNSUPPORTED\"}]}}";
        assert VeloGemini.friendlyError(401, unsupported).contains("Copy key");
        String blocked = "{\"error\":{\"code\":403,\"status\":\"PERMISSION_DENIED\",\"message\":\"Requests to this API "
                + "generativelanguage.googleapis.com method google.ai.generativelanguage.v1beta.GenerativeService."
                + "GenerateContent are blocked.\"}}";
        assert VeloGemini.friendlyError(403, blocked).contains("AQ.");
        assert VeloGemini.friendlyError(403, "{}").contains("chưa được phép");
        assert VeloGemini.friendlyError(429, "{}").contains("hết lượt");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }
}
