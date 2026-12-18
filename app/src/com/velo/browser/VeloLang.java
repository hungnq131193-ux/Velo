package com.velo.browser;

import java.util.Locale;

/**
 * Language of a piece of text from its letters (1.1.8). The read-aloud uses it to pick the voice:
 * the offline Google voice switches to the language of each sentence or English phrase.
 */
final class VeloLang {

    private VeloLang() {
    }

    /**
     * Language of a piece of text, from its letters: scripts decide directly (kana → ja, hangul → ko, han →
     * zh, thai, cyrillic, arabic…); Latin text with Vietnamese letters is "vi", other Latin text follows the
     * page language when that is a Latin language, else "en". Returns {@code pageLang} (or "vi") for text
     * without letters.
     */
    public static String detectLang(String text, String pageLang) {
        String page = pageLang == null ? "" : pageLang.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        String page2 = page.length() >= 2 ? page.substring(0, page.indexOf('-') > 0 ? page.indexOf('-') : page.length()) : "";
        if (text == null) {
            return page.isEmpty() ? "vi" : page;
        }
        int latin = 0, vi = 0, kana = 0, hangul = 0, han = 0, thai = 0, cyr = 0, arab = 0, hebr = 0, deva = 0,
                greek = 0, khmer = 0, lao = 0;
        int n = Math.min(text.length(), 600);
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin++;
            } else if (c >= 0x00C0 && c <= 0x024F || c >= 0x1E00 && c <= 0x1EFF) {
                latin++;
                if (isVietnameseLetter(c)) {
                    vi++;
                }
            } else if (c >= 0x3040 && c <= 0x30FF) {
                kana++;
            } else if (c >= 0xAC00 && c <= 0xD7AF || c >= 0x1100 && c <= 0x11FF || c >= 0x3130 && c <= 0x318F) {
                hangul++;
            } else if (c >= 0x4E00 && c <= 0x9FFF || c >= 0x3400 && c <= 0x4DBF) {
                han++;
            } else if (c >= 0x0E00 && c <= 0x0E7F) {
                thai++;
            } else if (c >= 0x0400 && c <= 0x04FF) {
                cyr++;
            } else if (c >= 0x0600 && c <= 0x06FF) {
                arab++;
            } else if (c >= 0x0590 && c <= 0x05FF) {
                hebr++;
            } else if (c >= 0x0900 && c <= 0x097F) {
                deva++;
            } else if (c >= 0x0370 && c <= 0x03FF) {
                greek++;
            } else if (c >= 0x1780 && c <= 0x17FF) {
                khmer++;
            } else if (c >= 0x0E80 && c <= 0x0EFF) {
                lao++;
            }
        }
        int cjk = kana + hangul + han;
        int other = thai + cyr + arab + hebr + deva + greek + khmer + lao;
        int letters = latin + cjk + other;
        if (letters == 0) {
            return page.isEmpty() ? "vi" : page;
        }
        if (cjk + other > latin) {
            if (kana > 0 && kana * 20 >= cjk) {
                return "ja";
            }
            int best = Math.max(Math.max(hangul, han), other == 0 ? 0 : maxOf(thai, cyr, arab, hebr, deva, greek, khmer, lao));
            if (best == hangul && hangul > 0) {
                return "ko";
            }
            if (best == han && han > 0) {
                return page.startsWith("zh") ? page : (page2.equals("ja") ? "ja" : "zh");
            }
            if (best == thai) {
                return "th";
            }
            if (best == cyr) {
                return page2.equals("uk") ? "uk" : "ru";
            }
            if (best == arab) {
                return "ar";
            }
            if (best == hebr) {
                return "he";
            }
            if (best == deva) {
                return "hi";
            }
            if (best == greek) {
                return "el";
            }
            if (best == khmer) {
                return "km";
            }
            return "lo";
        }
        // Latin script
        if (vi >= 2 && vi * 25 >= latin || vi >= 1 && latin < 25) {
            return "vi";
        }
        String detectedLatin = detectLatinLanguage(text);
        if (detectedLatin != null) {
            return detectedLatin;
        }
        if (!page2.isEmpty() && !page2.equals("vi") && isLatinLanguage(page2)) {
            return page2;
        }
        return "en";
    }

    private static final java.util.Set<String> FR_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "est", "une", "dans", "pour", "avec", "les", "des", "pas", "plus", "sur", "sont", "mais", "comme",
            "cette", "tout", "nous", "vous", "leur", "aux", "très", "être", "même", "aussi", "c'est", "qu'il"));
    private static final java.util.Set<String> DE_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "ist", "und", "der", "die", "das", "nicht", "mit", "für", "auf", "sich", "dem", "den", "ein", "eine",
            "einem", "einer", "auch", "noch", "nach", "über", "schöne", "große"));
    private static final java.util.Set<String> ES_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "una", "con", "por", "para", "los", "las", "del", "está", "son", "como", "más", "pero", "sus",
            "esta", "entre", "cuando", "muy", "todos", "ciudad", "españa"));
    private static final java.util.Set<String> PT_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "não", "são", "uma", "com", "dos", "das", "pelo", "pela", "mais", "como", "mas", "seu", "sua",
            "muito", "muitas", "apenas", "também", "está", "você"));
    private static final java.util.Set<String> IT_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "della", "nella", "sono", "questo", "questa", "anche", "più", "città", "degli", "delle", "alla",
            "dalla", "come", "molto", "storia", "d'italia", "bellissima"));
    private static final java.util.Set<String> ID_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "yang", "dan", "tidak", "untuk", "dengan", "dari", "ini", "itu", "pada", "adalah", "dalam", "akan",
            "atau", "juga", "semua", "orang", "besar"));

    /** Distinguishes major Latin languages (fr/de/es/pt/it/id) from English even without a pageLang hint. */
    private static String detectLatinLanguage(String text) {
        String low = text.length() > 600 ? text.substring(0, 600).toLowerCase(Locale.ROOT)
                : text.toLowerCase(Locale.ROOT);
        int fr = 0, de = 0, es = 0, pt = 0, it = 0, id = 0, en = 0;
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if (c == 'ß' || c == 'ä' || c == 'ö' || c == 'ü') de += 2;
            else if (c == 'ñ' || c == '¿' || c == '¡') es += 3;
            else if (c == 'ã' || c == 'õ') pt += 3;
            else if (c == 'œ') fr += 3;
            else if (c == 'ç') { fr++; pt++; }
            else if (c == 'è' || c == 'ê') { fr++; it++; }
        }
        for (String raw : low.split("[^a-zA-Z\\u00C0-\\u024F']+")) {
            if (raw.isEmpty()) continue;
            if (FR_WORDS.contains(raw)) fr += 2;
            if (DE_WORDS.contains(raw)) de += 2;
            if (ES_WORDS.contains(raw)) es += 2;
            if (PT_WORDS.contains(raw)) pt += 2;
            if (IT_WORDS.contains(raw)) it += 2;
            if (ID_WORDS.contains(raw)) id += 2;
            if (EN_WORDS.contains(raw)) en += 2;
        }
        int best = maxOf(fr, de, es, pt, it, id);
        if (best < 4 || best <= en) {
            return null;
        }
        if (best == fr) return "fr";
        if (best == de) return "de";
        if (best == es) return "es";
        if (best == pt) return "pt";
        if (best == it) return "it";
        return "id";
    }

    private static int maxOf(int... v) {
        int m = 0;
        for (int x : v) {
            m = Math.max(m, x);
        }
        return m;
    }

    static boolean isLatinLanguage(String code) {
        switch (code) {
            case "en": case "fr": case "de": case "es": case "pt": case "it": case "nl": case "pl": case "tr":
            case "id": case "ms": case "fil": case "tl": case "sv": case "da": case "no": case "nb": case "fi":
            case "cs": case "sk": case "ro": case "hu": case "hr": case "sl": case "et": case "lv": case "lt":
            case "ca": case "eu": case "ga": case "sw": case "af": case "sq":
                return true;
            default:
                return false;
        }
    }

    /** True when unmarked Latin text contains >= 2 clear English function/common words (not just menu labels). */
    static boolean hasConfidentEnglishWords(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String low = text.length() > 600 ? text.substring(0, 600).toLowerCase(Locale.ROOT)
                : text.toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String raw : low.split("[^a-zA-Z\\u00C0-\\u024F']+")) {
            if (!raw.isEmpty() && EN_WORDS.contains(raw) && ++hits >= 2) {
                return true;
            }
        }
        return false;
    }

    /** Letters only Vietnamese uses among Latin languages (ă, ơ, ư, đ and the tone-marked vowels). */
    static boolean isVietnameseLetter(char c) {
        char l = Character.toLowerCase(c);
        if (l == 'ă' || l == 'ơ' || l == 'ư' || l == 'đ') {
            return true;
        }
        if (l >= 0x1EA0 && l <= 0x1EF9) {
            return true; // ạ ả ấ … ỹ (Latin Extended Additional, Vietnamese block)
        }
        return l == 'ĩ' || l == 'ũ' || l == 'ỳ';
    }

    /** Java locale for the phone's own voice. */
    public static Locale localeFor(String lang) {
        String l = lang == null || lang.isEmpty() ? "vi" : lang.toLowerCase(Locale.ROOT);
        if (l.startsWith("zh")) {
            return l.contains("tw") || l.contains("hant") ? Locale.TRADITIONAL_CHINESE : Locale.SIMPLIFIED_CHINESE;
        }
        if (l.equals("en")) {
            return Locale.US;
        }
        if (l.equals("vi")) {
            return new Locale("vi", "VN");
        }
        int dash = l.indexOf('-');
        return dash > 0 ? new Locale(l.substring(0, dash), l.substring(dash + 1).toUpperCase(Locale.ROOT))
                : new Locale(l);
    }

    /** BCP-47 speech locale for Gemini TTS speechConfig. */
    static String bcp47For(String lang) {
        String l = lang == null || lang.isEmpty() ? "vi" : lang.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (l.startsWith("zh")) {
            return l.contains("tw") || l.contains("hant") || l.contains("hk") ? "cmn-TW" : "cmn-CN";
        }
        int dash = l.indexOf('-');
        String base = dash > 0 ? l.substring(0, dash) : l;
        switch (base) {
            case "vi": return "vi-VN";
            case "en": return "en-US";
            case "ja": return "ja-JP";
            case "ko": return "ko-KR";
            case "fr": return "fr-FR";
            case "de": return "de-DE";
            case "es": return "es-ES";
            case "pt": return "pt-BR";
            case "it": return "it-IT";
            case "ru": return "ru-RU";
            case "uk": return "uk-UA";
            case "th": return "th-TH";
            case "ar": return "ar-XA";
            case "hi": return "hi-IN";
            case "id": return "id-ID";
            case "ms": return "ms-MY";
            case "nl": return "nl-NL";
            case "pl": return "pl-PL";
            case "tr": return "tr-TR";
            case "el": return "el-GR";
            case "he": case "iw": return "he-IL";
            case "sv": return "sv-SE";
            case "da": return "da-DK";
            case "no": case "nb": return "nb-NO";
            case "fi": return "fi-FI";
            case "cs": return "cs-CZ";
            case "ro": return "ro-RO";
            case "hu": return "hu-HU";
            default: return dash > 0 ? (base + "-" + l.substring(dash + 1).toUpperCase(Locale.ROOT)) : base;
        }
    }

    /** Language code expected by Google Translate's free translate_tts endpoint. */
    static String googleTtsLang(String lang) {
        String l = lang == null || lang.isEmpty() ? "vi" : lang.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (l.startsWith("zh")) {
            return l.contains("tw") || l.contains("hant") || l.contains("hk") ? "zh-TW" : "zh-CN";
        }
        int dash = l.indexOf('-');
        String base = dash > 0 ? l.substring(0, dash) : l;
        if ("he".equals(base)) return "iw";
        if ("fil".equals(base)) return "tl";
        if ("nb".equals(base)) return "no";
        return base;
    }

    /** English language name for Gemini TTS style directives. */
    static String englishNameFor(String lang) {
        String l = lang == null || lang.isEmpty() ? "vi" : lang.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (l.startsWith("zh")) {
            return l.contains("tw") || l.contains("hant") ? "Traditional Mandarin Chinese" : "Mandarin Chinese";
        }
        int dash = l.indexOf('-');
        String base = dash > 0 ? l.substring(0, dash) : l;
        switch (base) {
            case "vi": return "Northern Vietnamese (Hanoi)";
            case "en": return "English";
            case "ja": return "Japanese";
            case "ko": return "Korean";
            case "fr": return "French";
            case "de": return "German";
            case "es": return "Spanish";
            case "pt": return "Portuguese";
            case "it": return "Italian";
            case "ru": return "Russian";
            case "uk": return "Ukrainian";
            case "th": return "Thai";
            case "ar": return "Arabic";
            case "hi": return "Hindi";
            case "id": return "Indonesian";
            case "ms": return "Malay";
            case "nl": return "Dutch";
            case "pl": return "Polish";
            case "tr": return "Turkish";
            case "el": return "Greek";
            case "he": case "iw": return "Hebrew";
            case "km": return "Khmer";
            case "lo": return "Lao";
            default: return base.toUpperCase(Locale.ROOT);
        }
    }

    // ------------------------------------------------------------------ Vietnamese / English phrases

    /** English words that never occur as plain (unaccented) Vietnamese syllables. */
    private static final java.util.Set<String> EN_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "the", "and", "of", "for", "with", "is", "are", "was", "were", "be", "been", "this", "that", "these",
            "those", "you", "your", "we", "our", "they", "their", "she", "his", "her", "it", "its", "will",
            "would", "should", "could", "have", "has", "had", "not", "but", "from", "what", "how", "why", "when",
            "where", "who", "which", "there", "about", "into", "then", "just", "more", "most", "some",
            "all", "any", "only", "also", "very", "can't", "don't", "it's", "i'm", "by", "at", "or", "if", "as",
            "up", "out", "new", "one", "get", "make", "like", "time", "people", "world", "news", "free", "best"));

    /** English words that are also valid unaccented Vietnamese spellings: English only next to English. */
    private static final java.util.Set<String> EN_SHORT = new java.util.HashSet<String>(java.util.Arrays.asList(
            "i", "a", "an", "in", "on", "to", "so", "no", "do", "go", "my", "me", "much", "can", "man", "chip",
            "top", "hot", "at", "it", "up", "us", "be", "he", "we"));

    private static final java.util.Set<String> VI_INITIALS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "b", "c", "ch", "d", "g", "gh", "gi", "h", "k", "kh", "l", "m", "n", "ng", "ngh", "nh", "p", "ph",
            "q", "qu", "r", "s", "t", "th", "tr", "v", "x"));
    private static final java.util.Set<String> VI_FINALS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "c", "ch", "m", "n", "ng", "nh", "p", "t"));

    /** Common Vietnamese syllables written without accents: they end an English phrase. */
    private static final java.util.Set<String> VI_PLAIN = new java.util.HashSet<String>(java.util.Arrays.asList(
            "cho", "khi", "trong", "theo", "sau", "ra", "con", "anh", "em", "tin", "hai", "ba", "xem", "nghe",
            "va", "la", "co", "cua", "mot", "cac", "nhung", "voi", "tai", "nay", "thi", "ma", "nhu", "se", "da",
            "dang", "duoc", "ve", "di", "toi", "ban", "minh", "nam", "sang", "chi", "nhanh", "moi", "cung", "hay"));

    /**
     * Splits a chunk into {lang, text} pieces for the phone's voice: in Vietnamese text, runs of English
     * words (at least two, with a clearly English word among them) get the English voice; everything else
     * stays as given. Text of another language is returned whole.
     */
    static java.util.List<String[]> segments(String text, String lang) {
        return segments(text, lang, 2);
    }

    /**
     * Like {@link #segments(String, String)}, with configurable minimum length for embedded English spans:
     * offline voices use {@code 2} words, while neural voices use {@code 4} so 1-3 word brand names stay in
     * one continuous Vietnamese speaker breath without jarring mid-sentence voice jumps.
     */
    static java.util.List<String[]> segments(String text, String lang, int minEnglishWords) {
        java.util.List<String[]> out = new java.util.ArrayList<String[]>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        String base = lang == null || lang.isEmpty() ? "vi" : lang;
        if (!base.equals("vi")) {
            out.add(new String[]{base, text.trim()});
            return out;
        }
        int minWords = Math.max(2, minEnglishWords);
        String[] tok = text.trim().split("\\s+");
        // E = clearly English, V = Vietnamese (accented or a common unaccented syllable), N = neutral
        char[] type = new char[tok.length];
        for (int k = 0; k < tok.length; k++) {
            String w = coreOf(tok[k]);
            type[k] = !isPlainToken(tok[k]) || VI_PLAIN.contains(w) ? 'V' : isEnglishWord(w) ? 'E' : 'N';
        }
        boolean[] en = new boolean[tok.length];
        int i = 0;
        while (i < tok.length) {
            if (type[i] == 'V') {
                i++;
                continue;
            }
            int j = i;
            while (j < tok.length && type[j] != 'V') {
                j++;
                if (endsClause(tok[j - 1])) {
                    break;
                }
            }
            // span [i, j): trim neutral words at both ends, then it must be mostly English
            int from = i;
            int to = j - 1;
            while (from <= to && type[from] != 'E') {
                from++;
            }
            while (to >= from && type[to] != 'E') {
                to--;
            }
            int words = 0;
            int english = 0;
            for (int k = from; k <= to; k++) {
                if (!coreOf(tok[k]).isEmpty()) {
                    words++;
                    if (type[k] == 'E') {
                        english++;
                    }
                }
            }
            if (words >= 2 && english * 2 >= words) {
                // short words both languages spell alike ("I", "so", "in") join the English phrase they touch
                while (from - 1 >= i && EN_SHORT.contains(coreOf(tok[from - 1]))) {
                    from--;
                    words++;
                }
                while (to + 1 < j && EN_SHORT.contains(coreOf(tok[to + 1]))) {
                    to++;
                    words++;
                }
                if (words >= minWords) {
                    for (int k = from; k <= to; k++) {
                        en[k] = true;
                    }
                }
            }
            i = j;
        }
        StringBuilder cur = new StringBuilder();
        boolean curEn = false;
        for (int k = 0; k < tok.length; k++) {
            if (cur.length() > 0 && en[k] != curEn) {
                out.add(new String[]{curEn ? "en" : "vi", cur.toString()});
                cur.setLength(0);
            }
            if (cur.length() == 0) {
                curEn = en[k];
            } else {
                cur.append(' ');
            }
            cur.append(tok[k]);
        }
        if (cur.length() > 0) {
            out.add(new String[]{curEn ? "en" : "vi", cur.toString()});
        }
        return out;
    }

    /** A token with only ASCII letters, digits and punctuation (no Vietnamese letters). */
    static boolean isPlainToken(String t) {
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c > 0x7F && c != '\u2019' && c != '\u201C' && c != '\u201D') {
                return false;
            }
        }
        return true;
    }

    private static boolean endsClause(String t) {
        char c = t.charAt(t.length() - 1);
        return c == '.' || c == '!' || c == '?' || c == ';' || c == ':';
    }

    static String coreOf(String t) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = Character.toLowerCase(t.charAt(i));
            if (c >= 'a' && c <= 'z' || c == '\'' || c == '\u2019') {
                b.append(c == '\u2019' ? '\'' : c);
            }
        }
        String s = b.toString();
        while (s.startsWith("'")) {
            s = s.substring(1);
        }
        while (s.endsWith("'")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /**
     * True for a word Vietnamese spelling cannot produce: letters f, j, w, z; a final consonant other than
     * c, ch, m, n, ng, nh, p, t; an initial cluster such as br, cl, str; or a common English word.
     */
    static boolean isEnglishWord(String w) {
        if (w.isEmpty()) {
            return false;
        }
        if (EN_WORDS.contains(w) || w.indexOf('\'') >= 0) {
            return true;
        }
        if (w.length() == 1) {
            return false;
        }
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c == 'f' || c == 'j' || c == 'w' || c == 'z') {
                return true;
            }
        }
        // Vietnamese syllable: optional initial, one vowel group, optional final (c ch m n ng nh p t)
        int lead = 0;
        while (lead < w.length() && "aeiouy".indexOf(w.charAt(lead)) < 0) {
            lead++;
        }
        if (lead == w.length()) {
            return true; // no vowel at all ("html", "mp3"-like)
        }
        String init = w.substring(0, lead);
        if (!init.isEmpty() && !VI_INITIALS.contains(init)) {
            return true;
        }
        int nucEnd = lead;
        while (nucEnd < w.length() && "aeiouy".indexOf(w.charAt(nucEnd)) >= 0) {
            nucEnd++;
        }
        String fin = w.substring(nucEnd);
        int more = fin.length();
        for (int k = 0; k < fin.length(); k++) {
            if ("aeiouy".indexOf(fin.charAt(k)) >= 0) {
                more = k;
                break;
            }
        }
        if (more == fin.length() && !fin.isEmpty() && !VI_FINALS.contains(fin)) {
            return true;
        }
        // a Vietnamese syllable has one vowel group: two groups ("ma-chine", "i-phone") mean another language
        int groups = 0;
        boolean inVowel = false;
        for (int i = 0; i < w.length(); i++) {
            boolean v = "aeiouy".indexOf(w.charAt(i)) >= 0;
            if (v && !inVowel) {
                groups++;
            }
            inVowel = v;
        }
        if (groups >= 2) {
            return true;
        }
        // vowel clusters Vietnamese never writes unaccented ("ea", "ou", "ee", "oo")
        return w.contains("ea") || w.contains("ou") || w.contains("ee") || w.contains("oo");
    }
}
