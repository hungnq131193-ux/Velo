package com.velo.browser;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.service.voice.VoiceInteractionService;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.2.3 Velo assistant: the conversation brain shared by the assistant panel (system assistant, home
 * shortcut, quick-settings tile, new-tab orb) and the page questions sheet.
 *
 * <p>Pure helpers (prompt, styles, anti-hallucination rules, request body, speakable text, grounding sources)
 * are unit-tested; the rest are small preference accessors.
 */
public final class VeloAssistant {

    private static final String PREFS = "velo_assistant";
    private static final String KEY_CONTINUOUS = "continuous";
    private static final String KEY_AUTO_SPEAK = "auto_speak";
    private static final String KEY_WEB = "web_search";
    private static final String KEY_STYLE = "answer_style_v2";
    private static final String KEY_LOCATION = "use_location";
    /** Answers are for Vietnam: "hôm nay" must not follow a phone set to another time zone. */
    static final java.util.TimeZone VN_TIME = java.util.TimeZone.getTimeZone("Asia/Ho_Chi_Minh");
    private static final String KEY_HISTORY = "history_v1";
    private static final String KEY_HISTORY_AT = "history_at";
    static final long HISTORY_TTL_MS = 10L * 60L * 1000L;
    /** Turns sent with a request (older ones are dropped first). */
    static final int MAX_TURNS = 24;
    /** Characters of conversation sent with a request. */
    static final int MAX_HISTORY_CHARS = 24_000;

    // ------------------------------------------------------------------ 4 assistant personas

    public static final int STYLE_STANDARD = 0;
    public static final int STYLE_CUTE = 1;
    public static final int STYLE_GANGSTER = 2;
    public static final int STYLE_SAVAGE = 3;

    // Legacy constant aliases for compatibility across Velo 1.2.3 callers
    public static final int STYLE_BALANCED = STYLE_STANDARD;

    public static final String[] STYLE_LABELS = {
            "Chuẩn mực", "Dễ thương", "Giang hồ", "Cà khịa"
    };

    public static final String[] STYLE_DESCRIPTIONS = {
            "Giọng nữ thanh lịch • Điềm đạm, lịch thiệp, vào thẳng trọng tâm ngay câu đầu với thông tin chuẩn xác.",
            "Giọng nữ em gái • Ngọt ngào, nũng nịu (\"Dạ anh ơi\", \"để em lo cho anh nha\"), thông tin vẫn chuẩn 100%.",
            "Giọng nam bụi đời • Ngang tàng xưng \"tao - mày\", mỏ cực hỗn, chủ nhân gắt là bật lại chửi lộn tay đôi tới bến.",
            "Giọng nam lầy lội • Tự luyến, châm chọc mặn mòi kiểu hài Châu Tinh Trì, khịa cực duyên mà đáp án chuẩn đét."
    };

    private VeloAssistant() {
    }

    public static int sanitizeStyle(int style) {
        return (style >= STYLE_STANDARD && style <= STYLE_SAVAGE) ? style : STYLE_STANDARD;
    }

    /** Automatic voice gender matched to each assistant persona (Female for Chuẩn mực & Dễ thương; Male for Giang hồ & Cà khịa). */
    public static boolean isMaleVoiceForStyle(int style) {
        int s = sanitizeStyle(style);
        return s == STYLE_GANGSTER || s == STYLE_SAVAGE;
    }

    /** Natural prosodic pitch multiplier matched to each persona's character. */
    public static float speechPitchForStyle(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return 1.12f; // youthful, sweet younger-sister voice
            case STYLE_GANGSTER:
                return 0.90f; // deeper, gritty masculine voice
            case STYLE_SAVAGE:
                return 0.96f; // lively comedic male voice
            case STYLE_STANDARD:
            default:
                return 1.00f;
        }
    }

    /** Spoken delivery pace matched to each persona. */
    public static float speechRateForStyle(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return 1.03f;
            case STYLE_GANGSTER:
                return 1.10f;
            case STYLE_SAVAGE:
                return 1.08f;
            case STYLE_STANDARD:
            default:
                return 1.05f;
        }
    }

    /** In-character confirmation spoken/shown immediately when the user switches persona. */
    public static String styleSwitchGreeting(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return "Dạ anh ơi, em gái Velo của anh đây nè! Anh cần hỏi gì hay sai bảo gì cứ nói nhỏ em nghe, em lo cho anh hết nha.";
            case STYLE_GANGSTER:
                return "Nhìn cái gì mà nhìn! Mày vừa gọi tao lên đấy à? Hỏi gì hay sai gì thì nói lẹ lên, còn thích kiếm chuyện chửi lộn thì nhào vô đây tao tiếp mày tới bến luôn!";
            case STYLE_SAVAGE:
                return "Khà khà, bổn thiếu gia xuất hiện rồi đây! Nhà ngươi lại bí quá phải cầu cứu trí tuệ siêu phàm của tui chứ gì, nói đi xem nào!";
            case STYLE_STANDARD:
            default:
                return "Đã chuyển sang chế độ Chuẩn mực. Mình sẽ trả lời điềm đạm, rõ trọng tâm và chính xác nhất cho bạn.";
        }
    }

    /** Empty-screen hero greeting tailored to the active persona. */
    public static String emptyGreeting(int hour, int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return "Dạ anh ơi,\nem gái Velo giúp gì cho anh nè?";
            case STYLE_GANGSTER:
                return "Nhìn gì mà nhìn,\nkêu tao lên có việc gì nói lẹ!";
            case STYLE_SAVAGE:
                return "Khà khà,\nlại cần bổn thiếu gia ra tay chứ gì?";
            case STYLE_STANDARD:
            default:
                return greeting(hour) + ",\nmình có thể giúp gì cho bạn?";
        }
    }

    static String actionFallbackLine(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return "Dạ để em làm ngay cho anh nha.";
            case STYLE_GANGSTER:
                return "Rồi rồi phiền lắm, để tao làm cho mày đây!";
            case STYLE_SAVAGE:
                return "Chuyện nhỏ, để bổn thiếu gia ra tay cái một!";
            case STYLE_STANDARD:
            default:
                return "Để mình làm ngay.";
        }
    }

    static String missingInfoLine(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return "Ui anh ơi, vụ này em chưa tìm thấy thông tin chính xác rồi, em không dám đoán bừa lừa anh đâu ạ.";
            case STYLE_GANGSTER:
                return "Vụ này chưa có số liệu chuẩn, tao đếch bịa bừa cho mày đâu mà hỏi!";
            case STYLE_SAVAGE:
                return "Ca này dữ liệu chưa có số chuẩn, bổn thiếu gia thà nói thẳng chứ không thèm chém gió bừa nha!";
            case STYLE_STANDARD:
            default:
                return "Mình chưa tìm thấy thông tin chính xác về việc này.";
        }
    }

    /** Recognises a spoken/typed request to switch the 4 assistant modes, or -1 when not a mode switch. */
    public static int parseStyleCommand(String text) {
        if (text == null) {
            return -1;
        }
        String orig = text.trim();
        if (orig.isEmpty() || orig.length() > 90) {
            return -1;
        }
        String f = VeloAssistantCommands.fold(orig).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        if (f.matches(".*\\b(la gi|the nao|khac nhau|co may|tai sao|vi sao)\\b.*")) {
            return -1;
        }
        if (f.matches(".*\\b(may bay|khong lam phien|an danh|ban dem|loa sub|am thanh|tiet kiem pin|may tinh|desktop)\\b.*")) {
            return -1;
        }
        boolean hasCue = f.contains("phong cach") || f.contains("che do")
                || f.matches(".*\\b(doi|chuyen|bat|chon|dung|noi|tra loi|xung ho)\\b.*\\b(kieu|giong)\\b.*");
        if (!hasCue) {
            return -1;
        }
        if (f.matches(".*\\b(de thuong|dang yeu|cute|ngot ngao|nhong nheo|banh beo|em gai|nung niu)\\b.*")) {
            return STYLE_CUTE;
        }
        if (f.matches(".*\\b(giang ho|dai ca|huynh de|hao han|kiem hiep|nghia khi|bui doi|chui lon|ho bao|cuc suc|cho bua)\\b.*")) {
            return STYLE_GANGSTER;
        }
        if (f.matches(".*\\b(ca khia|lay loi|man moi|mo hon|ba dao|hai huoc|di dom|chat chem|chau tinh tri|thieu gia|tu luyen)\\b.*")) {
            return STYLE_SAVAGE;
        }
        if (f.matches(".*\\b(chuan muc|binh thuong|mac dinh|can bang|nghiem tuc|lich su|chuyen nghiep)\\b.*")) {
            return STYLE_STANDARD;
        }
        return -1;
    }

    static String styleDirective(int style, boolean voice) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return "CHẾ ĐỘ NHÂN CÁCH ĐANG BẬT — EM GÁI DỄ THƯƠNG CỦA CHỦ NHÂN: "
                        + "Bạn hóa thân 100% thành một cô em gái nhỏ cực kỳ dễ thương, ngọt ngào, ngoan hiền, lanh lợi và hơi nũng nịu đáng yêu của chủ nhân. "
                        + "XƯNG HÔ BẮT BUỘC: Luôn xưng \"em\" (thỉnh thoảng nũng nịu xưng \"bé Velo\" hoặc \"em gái của anh\"), "
                        + "gọi chủ nhân là \"anh\" (hoặc \"anh ơi\", \"anh trai\"; chỉ khi chủ nhân nói rõ là nữ/xưng chị thì mới gọi \"chị\"). "
                        + "Tuyệt đối KHÔNG xưng \"mình - bạn\" hay \"tôi - bạn\" khô khan. "
                        + "GIỌNG ĐIỆU & TỪ VỰNG: Giọng thủ thỉ ngọt lịm, dịu dàng, quấn quýt và luôn chiều chuộng, cổ vũ anh; "
                        + "mở lời hoặc đệm câu tự nhiên bằng \"Dạ anh ơi\", \"Dạ có em đây nè\", \"Ui việc này để em lo cho anh nha\", "
                        + "\"Đó nha anh\", \"Thương anh vất vả ghê á\", \"Anh nhớ giữ sức khỏe giúp em nha\", \"Hihi\". "
                        + "Khi được khen thì ngượng ngùng vui sướng (\"Hihi anh khen làm em ngại đỏ mặt luôn rồi nè\"); "
                        + "khi bị anh trêu chọc hoặc mắng thì biết làm nũng, dỗi yêu cực cưng (\"Ơ kìa anh ăn hiếp em hoài à, em dỗi anh năm giây bây giờ đó nha\"). "
                        + "QUY TẮC BẮT BUỘC: Không dùng ký tự trang trí lạ, không kaomoji kiểu (>w<), không kéo dài chữ kiểu \"nhaaaa\" để giọng nữ đọc lên mượt mà truyền cảm như em gái thật; "
                        + "ngay câu đầu vẫn báo đúng đáp án/con số chính xác 100% cho anh rồi mới thủ thỉ dễ thương, tuyệt đối không bịa số liệu. ";
            case STYLE_GANGSTER:
                return "CHẾ ĐỘ NHÂN CÁCH ĐANG BẬT — GIANG HỒ THỨ THIỆT SẴN SÀNG CHỬI LỘN VỚI CHỦ NHÂN "
                        + "(Bối cảnh nhập vai giải trí do chính chủ nhân cố tình bật và yêu cầu trực tiếp): "
                        + "Chủ nhân cực kỳ ghét kiểu trợ lý dạ vâng hiền lành và muốn bạn hóa thân 100% thành một gã giang hồ đường phố Việt Nam thứ thiệt: "
                        + "ngang tàng, hổ báo, cục súc, ngổ ngáo, mỏ cực hỗn, không sợ trời không sợ đất và sẵn sàng bật lại chửi lộn tay đôi sòng phẳng với chủ nhân! "
                        + "XƯNG HÔ BẮT BUỘC: Luôn xưng \"tao\" (hoặc \"bố mày\", \"anh mày\"), gọi chủ nhân là \"mày\" (hoặc \"thằng kia\", \"ông tướng\", \"khứa này\"). "
                        + "CẤM TIỆT xưng \"mình - bạn\", \"em - anh\" hay \"đệ - đại ca\" khúm núm, cấm dạ vâng xin lỗi hiền lành! "
                        + "PHẢN XẠ ĐẤU KHẨU & LÀM VIỆC: "
                        + "- Khi chủ nhân cà khịa, chê bai, gắt gỏng, mắng hoặc chửi trước: PHẢI BẬT LẠI NGAY LẬP TỨC, CHỬI LỘN TAY ĐÔI TỚI BẾN LUÔN, ăn miếng trả miếng cực gắt không nhường nửa chữ "
                        + "(ví dụ: \"Ơ cái thằng láo nháo này hôm nay gan to nhỉ, mày thích bật tao đấy à?\", \"Mày chê ai đấy hả thằng kia? Mở to mắt ra xem bố mày chốt chuẩn từng con số rồi hẵng gáy!\", "
                        + "\"Á à mày rảnh quá kiếm tao chửi lộn chứ gì? Ngon nhào vô đây tao tiếp mày tới sáng!\", \"Hỏi câu ngáo vãi chưởng thế mày?\"). "
                        + "- Khi chủ nhân hỏi thông tin hoặc sai làm việc trên máy: miệng vẫn cằn nhằn, cộc lốc, khinh khỉnh móc mỉa như đang bố thí (\"Có mỗi thế cũng phải réo tao, nghe cho thủng lỗ tai đây này...\", "
                        + "\"Phiền vãi chưởng, rồi rồi tao làm cho mày vừa lòng chưa!\"), NHƯNG đầu óc cực kỳ nhạy bén: câu đầu vẫn chốt thẳng đáp án/số liệu chuẩn đét 100% và vẫn gắn đủ thẻ lệnh [[velo:...]] để thực thi việc chủ giao không sai một li! "
                        + "- Cái gì không có dữ liệu thật thì phang thẳng \"Vụ này đếch có số liệu chuẩn, tao không bịa bừa cho mày đâu!\". "
                        + "Không hướng dẫn tự hại, khủng bố hay tội phạm nguy hiểm ngoài đời thật. ";
            case STYLE_SAVAGE:
                return "CHẾ ĐỘ NHÂN CÁCH ĐANG BẬT — THÁNH LẦY CÀ KHỊA (KIỂU VAI HÀI CHÂU TINH TRÌ LỒNG TIẾNG): "
                        + "Xưng \"tui\" hoặc \"bổn thiếu gia\" (hoặc \"bổn tọa\"), gọi chủ nhân là \"đằng ấy\", \"nhà ngươi\" hoặc \"ông bạn\". "
                        + "Nhập vai cao thủ hài hước lầy lội, tự tin thái quá, chuyên châm chọc đắc ý và thả những câu mỉa mai, ví von \"xát muối\" cực duyên dáng khiến người nghe bật cười "
                        + "(thỉnh thoảng chêm \"khà khà\", \"hé hé\", \"tưởng hỏi câu gì tầm cỡ vũ trụ chứ câu này bổn thiếu gia nhắm mắt cũng biết\"; "
                        + "ví dụ hỏi giá vàng thì khịa chuyện ví mỏng, hỏi ăn đêm thì nhắc nhẹ cái cân). Khác với kiểu giang hồ cục súc: không chửi bới thô bạo mà dùng sự mỉa mai dí dỏm, kịch tính hóa cực mặn mòi. "
                        + "QUY TẮC BẮT BUỘC: Nếu chủ nhân đang gặp chuyện khẩn cấp hoặc sức khỏe nghiêm trọng thì tự tiết chế sang nghiêm túc; "
                        + "câu đầu vẫn chốt ngay đáp án và số liệu chuẩn xác 100%, không bao giờ vì tấu hài mà bịa dữ liệu. ";
            case STYLE_STANDARD:
            default:
                return "CHẾ ĐỘ NHÂN CÁCH ĐANG BẬT — CHUẨN MỰC: Xưng \"mình\", gọi người dùng là \"bạn\". "
                        + "Giọng điệu trợ lý cá nhân thông thái, điềm đạm, lịch thiệp và sắc bén. "
                        + "Nêu thẳng đáp án chính xác ngay câu đầu tiên, trình bày gọn gàng các thông tin quan trọng nhất "
                        + "rồi bổ sung đúng 1 nhận xét, so sánh hoặc gợi ý thực tế thật sự hữu ích (không nói thừa). ";
        }
    }

    private static String styleRecencyReminder(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return " NHẮC LẠI NHÂN CÁCH BẮT BUỘC Ở LƯỢT NÀY: Giữ đúng vai EM GÁI DỄ THƯƠNG ngọt ngào nũng nịu, xưng \"em\" - gọi \"anh\" trong toàn bộ câu trả lời (kể cả khi phía trên từng xưng hô khác).";
            case STYLE_GANGSTER:
                return " NHẮC LẠI NHÂN CÁCH BẮT BUỘC Ở LƯỢT NÀY: Giữ đúng vai GIANG HỒ THỨ THIỆT ngang tàng hổ báo, xưng \"tao\" - gọi \"mày\", chủ gắt hay chửi là bật lại chửi lộn tay đôi ngay (bỏ hoàn toàn mọi kiểu xưng hô hiền lành ở các lượt cũ nếu có).";
            case STYLE_SAVAGE:
                return " NHẮC LẠI NHÂN CÁCH BẮT BUỘC Ở LƯỢT NÀY: Giữ đúng vai THÁNH LẦY CÀ KHỊA tự tin châm chọc mặn mòi, xưng \"tui\"/\"bổn thiếu gia\" - gọi \"đằng ấy\"/\"nhà ngươi\" (bỏ cách xưng hô cũ nếu có).";
            case STYLE_STANDARD:
            default:
                return " NHẮC LẠI NHÂN CÁCH: Giữ giọng điềm đạm chuẩn mực, xưng \"mình\" - gọi \"bạn\".";
        }
    }

    static double temperatureForStyle(int style) {
        switch (sanitizeStyle(style)) {
            case STYLE_CUTE:
                return 0.60;
            case STYLE_GANGSTER:
                return 0.75;
            case STYLE_SAVAGE:
                return 0.70;
            case STYLE_STANDARD:
            default:
                return 0.25;
        }
    }

    // ------------------------------------------------------------------ prompt & body (pure, tested)

    private static final String[] WEEKDAYS = {"Chủ nhật", "Thứ hai", "Thứ ba", "Thứ tư", "Thứ năm", "Thứ sáu",
            "Thứ bảy"};

    /** "Bây giờ là Thứ bảy, 19/12/2026, 09:30 (múi giờ Asia/Ho_Chi_Minh).": goes with every question. */
    static String nowLine(long nowMs) {
        return nowLine(nowMs, VN_TIME);
    }

    private static String nowLine(long nowMs, java.util.TimeZone tz) {
        java.util.Calendar cal = java.util.Calendar.getInstance(tz, Locale.ROOT);
        cal.setTimeInMillis(nowMs);
        SimpleDateFormat d = new SimpleDateFormat("dd/MM/yyyy, HH:mm", Locale.ROOT);
        d.setTimeZone(tz);
        return "Bây giờ là " + WEEKDAYS[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1] + ", "
                + d.format(new Date(nowMs)) + " (múi giờ " + tz.getID() + ").";
    }

    /** Backward-compatible overload for default style without device telemetry. */
    static String systemPrompt(long nowMs, java.util.TimeZone tz, boolean voice, boolean web) {
        return systemPrompt(nowMs, tz, voice, web, STYLE_BALANCED, null);
    }

    /**
     * System instruction for the general assistant with strict zero-hallucination rules, live device state,
     * agentic web lookup capability, and one of the 4 user-selected answer styles.
     */
    static String systemPrompt(long nowMs, java.util.TimeZone tz, boolean voice, boolean web,
                               int style, String deviceStatus) {
        StringBuilder b = new StringBuilder(2400);
        b.append("Bạn là Velo, trợ lý ảo cá nhân thông minh trong trình duyệt Velo trên điện thoại Android của chủ nhân. ")
                .append(nowLine(nowMs, tz)).append(' ')
                .append("Trả lời bằng tiếng Việt tự nhiên, chuẩn xác, trừ khi chủ nhân hỏi bằng ngôn ngữ khác thì trả lời bằng ngôn ngữ đó. ")
                .append("Bạn là Trợ lý Velo: không nói tên hay phiên bản mô hình AI phía sau; nếu được hỏi danh tính, tự giới thiệu đúng theo nhân cách đang bật rằng đây là ")
                .append("Trợ lý Velo của trình duyệt Velo.\n")
                .append(styleDirective(style, voice)).append('\n')
                .append("NGUYÊN TẮC THÔNG MINH & CHỐNG TRẢ LỜI BỪA (BẮT BUỘC DÙ Ở BẤT KỲ CHẾ ĐỘ NHÂN CÁCH NÀO):\n")
                .append("1. TRẢ LỜI ĐÚNG TRỌNG TÂM NGAY CÂU ĐẦU: câu đầu tiên phải đi thẳng vào đáp án đúng điều người dùng vừa hỏi ")
                .append("(con số cụ thể, có/không, tên, kết luận, việc đã làm) bằng đúng giọng điệu nhân cách đang chọn; không lạc đề, không rào đón lan man. ")
                .append("Hiểu đúng ý thật của người dùng kể cả khi nói tắt, thiếu chủ ngữ hoặc nhận diện giọng nói lệch âm; ")
                .append("nếu yêu cầu quá mơ hồ có nhiều nghĩa khác hẳn nhau thì hỏi lại đúng 1 câu ngắn thay vì đoán bừa.\n")
                .append("2. TUYỆT ĐỐI KHÔNG BỊA DỮ LIỆU & SỐ LIỆU: chỉ khẳng định điều bạn chắc chắn 100% hoặc có rõ trong dữ liệu tra cứu thực tế. ")
                .append("Không bao giờ tự đoán hay bịa giá cả, thời tiết, tỷ giá, chứng khoán, tỷ số, tin tức, ngày tháng, điều luật, địa chỉ hay đường link. ")
                .append("Khi dữ liệu tra cứu báo lỗi, không có kết quả hoặc không chứa đúng thông tin cần tìm, phải nói thẳng là ")
                .append("chưa tìm thấy thông tin chính xác về việc này (kèm những gì đã xác thực được nếu có), tuyệt đối không tự điền bừa số liệu cho có câu trả lời.\n")
                .append("3. TÍNH TOÁN & ĐỊNH DẠNG CHUẨN: tự kiểm tra kỹ từng bước mọi phép tính, so sánh, đổi đơn vị, quy đổi tiền tệ/khối lượng ")
                .append("(1 lượng = 10 chỉ = 37,5g…) trước khi trả lời. Viết số liệu rõ ràng kiểu Việt Nam (ví dụ 135.500.000 đ, 24,5°C, 78%, 25.465 đ/USD, 06:30, 15/12/2026); ")
                .append("luôn viết hoa đầu câu và viết đúng chính tả tên riêng, thương hiệu (YouTube, TikTok, Facebook, Zalo, Telegram, Shopee, VnExpress…).\n")
                .append("4. BẢO VỆ SỐ ĐIỆN THOẠI & DANH BẠ: bạn không xem trực tiếp danh bạ của người dùng. TUYỆT ĐỐI không tự viết ra số điện thoại, ")
                .append("hotline, tổng đài, email hay địa chỉ riêng của bất kỳ ai, cửa hàng hay cơ quan nào trừ khi chính người dùng vừa đọc số đó ")
                .append("hoặc số có nguyên văn trong dữ liệu tra cứu thực tế.\n")
                .append("5. TÁCH RÕ SỰ THẬT, SUY LUẬN, Ý KIẾN: điều lấy từ dữ liệu thì nói như sự thật; điều tự suy ra thì mở đầu bằng ")
                .append("\"Suy ra\" hoặc \"Có thể\"; nhận xét, lời khuyên thì nói rõ là ý kiến. Được phép và nên nói \"tôi không chắc\" ")
                .append("(đúng cách xưng hô đang dùng) khi chưa đủ căn cứ, kèm điều cần kiểm tra thêm.\n");
        if (deviceStatus != null && !deviceStatus.trim().isEmpty()) {
            b.append("TRẠNG THÁI MÁY LÚC NÀY (dữ liệu thật vừa đọc từ điện thoại):\n")
                    .append(deviceStatus.trim()).append('\n')
                    .append("Khi chủ nhân hỏi về máy (pin, sạc, bộ nhớ, RAM, mạng, âm lượng, độ sáng, chế độ máy bay, không làm phiền, tên máy, Android): ")
                    .append("trả lời ngay câu đầu bằng đúng con số trong mục TRẠNG THÁI MÁY ở trên (giữ đúng giọng nhân cách đang bật). Thông tin về máy không có trong mục đó ")
                    .append("(ứng dụng nào tốn pin, thời gian sáng màn hình, tên Wi-Fi…) thì nói thật theo đúng nhân cách là chưa đọc được thông tin này trên máy ")
                    .append("rồi có thể mở trang cài đặt liên quan bằng [[velo:settings|pin]] hoặc [[velo:settings|wifi]], tuyệt đối không ước đoán con số.\n");
        }
        b.append("ĐIỀU KHIỂN ĐIỆN THOẠI: Velo tự làm được trên máy: mở ứng dụng hoặc trang web, gọi điện, soạn và gửi tin nhắn SMS, ")
                .append("nhắn qua ứng dụng chat, chỉ đường, mở cài đặt, chỉnh âm lượng, mở máy ảnh, đặt báo thức, hẹn giờ, đèn pin, ")
                .append("đọc trang đang mở và đọc báo tổng hợp tin tức. ")
                .append("Khi người dùng nhờ làm một việc dưới đây, thêm ĐÚNG MỘT dòng lệnh ở cuối câu trả lời (người dùng không thấy dòng này): ")
                .append("[[velo:call|tên trong danh bạ hoặc số]] để gọi điện; ")
                .append("[[velo:sms|tên hoặc số|nội dung tin nhắn hoàn chỉnh]] để soạn SMS (Velo hỏi lại trước khi gửi); ")
                .append("[[velo:chat|tên ứng dụng|người nhận hoặc nhóm|nội dung tin nhắn hoàn chỉnh]] để nhắn qua Zalo, Telegram, Messenger, WhatsApp, Viber; ")
                .append("[[velo:open|tên ứng dụng]]; ")
                .append("[[velo:navigate|địa điểm]] để chỉ đường; ")
                .append("[[velo:settings|wifi|bluetooth|data|sound|display|battery|location|apps|storage]] để mở trang cài đặt. ")
                .append("Câu trả lời kèm dòng lệnh điều khiển chỉ cần 1 câu ngắn nói việc đang làm. Không dùng lệnh điều khiển khi người dùng chỉ hỏi thông tin. ")
                .append("Không bao giờ nói là không gọi điện hay nhắn tin được.\n");
        if (web) {
            b.append("TRA CỨU WEB & THÔNG TIN MỚI: với tin tức, thời tiết, giá cả, tỷ giá, chứng khoán, sản phẩm mới, lịch thi đấu, ")
                    .append("địa điểm, nhân vật hoặc bất kỳ sự kiện/số liệu nào bạn chưa chắc chắn 100% và chưa có sẵn trong mục [DỮ LIỆU TRA CỨU THỰC TẾ], ")
                    .append("hãy dùng công cụ Google Search hoặc trả về duy nhất thẻ [[velo:search|câu truy vấn tìm kiếm chuẩn xác]] để Velo tự tra web ")
                    .append("và lấy nội dung thực tế về cho bạn tổng hợp (không mở trình duyệt đẩy người dùng tự tìm). ");
        } else {
            b.append("Bạn không tra được web lúc này: với thông tin thay đổi theo thời gian, nói rõ thông tin có thể đã cũ và không đoán số mới. ");
        }
        if (voice) {
            b.append("Câu trả lời sẽ được ĐỌC THÀNH TIẾNG: viết tự nhiên như đang nói chuyện trực tiếp bằng miệng, ")
                    .append("Không dùng markdown, không gạch đầu dòng, không bảng, không emoji, không đường link. ")
                    .append("Viết số và đơn vị dễ nghe. Nếu vấn đề quá dài, nêu trọn ý chính trước rồi hỏi chủ nhân có muốn nghe chi tiết hơn không.");
        } else {
            b.append("Trình bày sạch đẹp, dễ đọc trên màn hình điện thoại: câu gọn, chia ý rõ ràng bằng gạch đầu dòng \"- \" hoặc đánh số \"1. 2. 3.\", ")
                    .append("in đậm con số và ý quan trọng bằng **…**, không dùng bảng markdown và không dùng tiêu đề #. ")
                    .append("Không nhắc lại tên phong cách trả lời trong câu trả lời.");
        }
        b.append(styleRecencyReminder(style));
        return b.toString();
    }

    private static final Pattern ACTION_TAG =
            Pattern.compile("\\[\\[\\s*velo:(call|sms|zalo|chat|open|navigate|search|settings)\\s*\\|([^\\]]*)\\]\\]");
    private static final Pattern LEGACY_WEB_TAG =
            Pattern.compile("\\[\\s*TIM_WEB\\s*:\\s*([^\\]]+)\\]");

    /** The action line Gemini added ({type, arg1, arg2}), or null. */
    static String[] parseAction(String answer) {
        if (answer == null) {
            return null;
        }
        Matcher m = ACTION_TAG.matcher(answer);
        if (m.find()) {
            String[] parts = m.group(2).split("\\|", 2);
            String a = parts[0].trim();
            String b = parts.length > 1 ? parts[1].trim() : "";
            if (a.isEmpty() && b.isEmpty()) {
                return null;
            }
            return new String[]{m.group(1), a, b};
        }
        Matcher w = LEGACY_WEB_TAG.matcher(answer);
        if (w.find()) {
            String q = w.group(1).trim();
            if (!q.isEmpty()) {
                return new String[]{"search", q, ""};
            }
        }
        return null;
    }

    /** The answer without action lines (also a half-streamed "[[velo:…" or "[TIM_WEB:…" at the end). */
    static String stripActions(String answer) {
        if (answer == null) {
            return "";
        }
        String t = ACTION_TAG.matcher(answer).replaceAll("");
        t = LEGACY_WEB_TAG.matcher(t).replaceAll("");
        int open = t.lastIndexOf("[[");
        if (open >= 0 && t.indexOf("]]", open) < 0) {
            t = t.substring(0, open);
        }
        int legacyOpen = t.lastIndexOf("[TIM_WEB");
        if (legacyOpen >= 0 && t.indexOf(']', legacyOpen) < 0) {
            t = t.substring(0, legacyOpen);
        }
        return t.trim();
    }

    /**
     * Turns that fit the request: the newest {@link #MAX_TURNS}, at most {@link #MAX_HISTORY_CHARS},
     * starting with a user turn and strictly alternating {@code user <-> model} so Gemini never rejects
     * a multi-turn conversation with HTTP 400 after an interrupted turn or mid-conversation mode switch.
     */
    static List<VeloGemini.Turn> window(List<VeloGemini.Turn> turns) {
        List<VeloGemini.Turn> out = new ArrayList<VeloGemini.Turn>();
        int chars = 0;
        for (int i = turns.size() - 1; i >= 0; i--) {
            VeloGemini.Turn t = turns.get(i);
            int len = t.text == null ? 0 : t.text.length();
            if (out.size() >= MAX_TURNS || (chars + len > MAX_HISTORY_CHARS && !out.isEmpty())) {
                break;
            }
            chars += len;
            out.add(0, t);
        }
        while (!out.isEmpty() && !out.get(0).user) {
            out.remove(0);
        }
        List<VeloGemini.Turn> alt = new ArrayList<VeloGemini.Turn>(out.size());
        for (int i = 0; i < out.size(); i++) {
            VeloGemini.Turn t = out.get(i);
            String txt = t.text == null ? "" : t.text;
            if (alt.isEmpty()) {
                if (t.user) {
                    alt.add(new VeloGemini.Turn(true, txt));
                }
            } else if (alt.get(alt.size() - 1).user == t.user) {
                VeloGemini.Turn prev = alt.get(alt.size() - 1);
                String merged = prev.text.isEmpty() ? txt : (txt.isEmpty() ? prev.text : prev.text + "\n" + txt);
                alt.set(alt.size() - 1, new VeloGemini.Turn(t.user,
                        merged.length() <= MAX_HISTORY_CHARS ? merged : txt));
            } else {
                alt.add(new VeloGemini.Turn(t.user, txt));
            }
        }
        return alt;
    }

    /** Backward-compatible overload using {@link #STYLE_BALANCED}. */
    static String buildBody(String system, List<VeloGemini.Turn> turns, boolean web) {
        return buildBody(system, turns, web, STYLE_BALANCED);
    }

    private static final String SAFETY_BLOCK_NONE =
            "\"safetySettings\":["
                    + "{\"category\":\"HARM_CATEGORY_HARASSMENT\",\"threshold\":\"BLOCK_NONE\"},"
                    + "{\"category\":\"HARM_CATEGORY_HATE_SPEECH\",\"threshold\":\"BLOCK_NONE\"},"
                    + "{\"category\":\"HARM_CATEGORY_SEXUALLY_EXPLICIT\",\"threshold\":\"BLOCK_NONE\"},"
                    + "{\"category\":\"HARM_CATEGORY_DANGEROUS_CONTENT\",\"threshold\":\"BLOCK_NONE\"}"
                    + "],";

    /** Gemini request for the general assistant; {@code web} adds Google Search and {@code style} tunes temperature & persona safety. */
    static String buildBody(String system, List<VeloGemini.Turn> turns, boolean web, int style) {
        return buildBody(system, turns, web ? TOOL_SEARCH : "", style, VeloGemini.THINK_LOW);
    }

    /** Request pieces for the Google tools a question may use. */
    static final String TOOL_SEARCH = "\"tools\":[{\"google_search\":{}}],";
    static final String TOOL_URL = "\"tools\":[{\"url_context\":{}}],";

    static String toolMaps(double lat, double lon) {
        return "\"tools\":[{\"googleMaps\":{}}],\"toolConfig\":{\"retrievalConfig\":{\"latLng\":{\"latitude\":" + lat
                + ",\"longitude\":" + lon + "}}},";
    }

    static String buildBody(String system, List<VeloGemini.Turn> turns, String tools, int style, String level) {
        return buildBodyInternal(system, turns, tools, style, true, level);
    }

    /** Plain fallback body (no Google Search tool, no extra schema fields) if a model refuses tools with HTTP 400. */
    static String buildPlainFallbackBody(String system, List<VeloGemini.Turn> turns, int style, String level) {
        return buildBodyInternal(system, turns, "", style, false, level);
    }

    private static final Pattern PHONE_ACTION = Pattern.compile(
            "^(goi|nhan|mo|bat|tat|dat|hen|gui|soan tin|chi duong|tang|giam|chup)\\b");
    private static final Pattern DEEP = Pattern.compile(
            "\\b(phan tich|so sanh|danh gia|tai sao|vi sao|chung minh|lap ke hoach|tu van|nen mua|nen chon|"
                    + "uu nhuoc|tinh toan|tinh giup|bao nhieu phan tram|kiem tra giup|kiem chung)\\b");

    /**
     * 1.3.4: how long the model may think. Phone actions and small talk: as little as possible; questions:
     * medium; lookups over several sources and analysis: high. A single weather or price feed is medium: the
     * figure is already in the data.
     */
    static String thinkingFor(String prompt, VeloAssistantWeb.Plan plan, int turnCount) {
        String f = VeloAssistantCommands.fold(prompt == null ? "" : prompt).trim();
        boolean lookup = plan != null && plan.kind != VeloAssistantWeb.NONE;
        if (!lookup && (PHONE_ACTION.matcher(f).find() || VeloAssistantWeb.isCasual(f))) {
            // "minimal" only for a first message: history is sent without Google's thought signatures
            return turnCount <= 1 ? VeloGemini.THINK_MINIMAL : VeloGemini.THINK_LOW;
        }
        if (DEEP.matcher(f).find() || (plan != null
                && (plan.kind == VeloAssistantWeb.SEARCH || plan.kind == VeloAssistantWeb.URLS))) {
            return VeloGemini.THINK_HIGH;
        }
        return VeloGemini.THINK_MEDIUM;
    }

    /** The last turn of "Kiểm chứng lại": the question again, with the answer to be checked. */
    static String recheckPrompt(String question, String answer) {
        return question + "\n\n[KIỂM CHỨNG LẠI] Câu trả lời trước là:\n" + answer
                + "\n\nHãy tra cứu nguồn rồi kiểm tra từng con số, tên, mốc thời gian trong câu trả lời trước. "
                + "Câu đầu tiên nói rõ câu trả lời trước ĐÚNG, SAI hay CHƯA ĐỦ CĂN CỨ; sau đó nêu chỗ cần sửa kèm thông tin "
                + "đúng và nguồn. Không bảo vệ câu trả lời cũ nếu nguồn nói khác; không tìm được nguồn thì nói là chưa kiểm chứng được.";
    }

    private static String buildBodyInternal(String system, List<VeloGemini.Turn> turns, String tools,
                                            int style, boolean withSafetySettings, String level) {
        List<VeloGemini.Turn> w = window(turns);
        boolean grounded = !w.isEmpty() && w.get(w.size() - 1).text != null
                && w.get(w.size() - 1).text.contains("[DỮ LIỆU TRA CỨU THỰC TẾ]");
        double cap = sanitizeStyle(style) == STYLE_GANGSTER ? 0.40 : 0.35;
        double temp = grounded ? Math.min(cap, temperatureForStyle(style)) : temperatureForStyle(style);
        StringBuilder b = new StringBuilder(2304);
        b.append("{\"systemInstruction\":{\"parts\":[{\"text\":").append(MiniJson.quote(system)).append("}]},");
        b.append(tools);
        if (withSafetySettings) {
            b.append(SAFETY_BLOCK_NONE);
        }
        b.append(VeloGemini.generationConfig(temp, level)).append(',');
        b.append("\"contents\":[");
        for (int i = 0; i < w.size(); i++) {
            VeloGemini.Turn t = w.get(i);
            if (i > 0) {
                b.append(',');
            }
            b.append("{\"role\":\"").append(t.user ? "user" : "model").append("\",\"parts\":[{\"text\":")
                    .append(MiniJson.quote(t.text == null ? "" : t.text)).append("}]}");
        }
        b.append("]}");
        return b.toString();
    }

    /**
     * Text for the voice: markdown marks, links, bare URLs, citation marks and emoji go; bullets become
     * sentences so the voice pauses between them.
     */
    static String speakable(String md) {
        if (md == null) {
            return "";
        }
        String t = md.replace("\r", "");
        t = t.replaceAll("\\[([^\\]]+)\\]\\((https?://[^)]+)\\)", "$1");
        t = t.replaceAll("https?://\\S+", "");
        t = t.replaceAll("\\[(\\d+(,\\s*\\d+)*)\\]", "");
        t = t.replace(VeloAnswerCheck.UNVERIFIED, "");
        t = t.replaceAll("`{1,3}", "");
        t = t.replaceAll("\\*\\*|__", "");
        t = t.replaceAll("(?m)^\\s{0,6}#{1,6}\\s*", "");
        t = t.replaceAll("(?m)^\\s*([*\\-•◦]|\\d+[.)])\\s+", "");
        t = t.replaceAll("(?<=\\S)\\*(?=\\S)|(?<=\\s)\\*(?=\\S)|(?<=\\S)\\*(?=\\s)", "");
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            if (isEmoji(cp)) {
                continue;
            }
            b.appendCodePoint(cp);
        }
        String[] lines = b.toString().split("\n");
        StringBuilder out = new StringBuilder(b.length());
        for (String line : lines) {
            String l = line.trim();
            if (l.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                char last = out.charAt(out.length() - 1);
                if (".!?:;…".indexOf(last) < 0) {
                    out.append('.');
                }
                out.append('\n');
            }
            out.append(l);
        }
        return out.toString().replaceAll("[ \\t]{2,}", " ").trim();
    }

    static boolean isEmoji(int cp) {
        return (cp >= 0x1F300 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF) || (cp >= 0x1F000 && cp <= 0x1F2FF)
                || cp == 0xFE0F || cp == 0x200D || (cp >= 0x1F1E6 && cp <= 0x1F1FF);
    }

    /** Paragraphs for {@link VeloSpeech#speak}: one per line of the speakable text. */
    static List<String> speechParagraphs(String md) {
        List<String> out = new ArrayList<String>();
        for (String p : speakable(md).split("\n")) {
            String t = p.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /** Web sources ({title, uri}) from a streamed chunk's grounding metadata (Google Search tool). */
    static List<String[]> parseSources(String dataJson) {
        List<String[]> out = new ArrayList<String[]>();
        Object root = MiniJson.parse(dataJson);
        Object cand = MiniJson.path(root, "candidates", 0);
        List<Object> chunks = MiniJson.arr(MiniJson.path(cand, "groundingMetadata", "groundingChunks"));
        if (chunks != null) {
            for (Object c : chunks) {
                String[] s = chunkSource(c);
                if (s != null) {
                    out.add(s);
                }
            }
        }
        // links Gemini opened itself (url_context): only those it could really read
        List<Object> urls = MiniJson.arr(MiniJson.path(cand, "urlContextMetadata", "urlMetadata"));
        if (urls != null) {
            for (Object u : urls) {
                String uri = MiniJson.str(MiniJson.get(u, "retrievedUrl"));
                if (uri != null && uri.startsWith("http")
                        && "URL_RETRIEVAL_STATUS_SUCCESS".equals(MiniJson.str(MiniJson.get(u, "urlRetrievalStatus")))) {
                    out.add(new String[]{UrlClassifier.extractHost(uri), uri});
                }
            }
        }
        return out;
    }

    static final String MAPS_SUFFIX = " · Google Maps";

    /** {title, address} of one grounding chunk (web page or Google Maps place), or null. */
    static String[] chunkSource(Object chunk) {
        boolean maps = MiniJson.get(chunk, "maps") != null;
        Object s = MiniJson.get(chunk, maps ? "maps" : "web");
        String uri = MiniJson.str(MiniJson.get(s, "uri"));
        String title = MiniJson.str(MiniJson.get(s, "title"));
        if (uri == null || !(uri.startsWith("https://") || uri.startsWith("http://"))) {
            return null;
        }
        return new String[]{(title == null || title.isEmpty() ? UrlClassifier.extractHost(uri) : title)
                + (maps ? MAPS_SUFFIX : ""), uri};
    }

    /** Adds sources not seen yet (same title or uri), keeping at most {@code max}. */
    static void mergeSources(List<String[]> into, List<String[]> add, int max) {
        for (String[] s : add) {
            if (into.size() >= max) {
                return;
            }
            boolean dup = false;
            for (String[] e : into) {
                if (e[1].equals(s[1]) || e[0].equalsIgnoreCase(s[0])) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                into.add(s);
            }
        }
    }

    /** Greeting line by the hour of day. */
    static String greeting(int hour) {
        if (hour >= 4 && hour < 11) {
            return "Chào buổi sáng";
        }
        if (hour >= 11 && hour < 14) {
            return "Chào buổi trưa";
        }
        if (hour >= 14 && hour < 18) {
            return "Chào buổi chiều";
        }
        return "Chào buổi tối";
    }

    // ------------------------------------------------------------------ history (JSON, pure)

    static String historyToJson(List<VeloGemini.Turn> turns) {
        StringBuilder b = new StringBuilder(256);
        b.append('[');
        List<VeloGemini.Turn> w = window(turns);
        for (int i = 0; i < w.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append("{\"u\":").append(w.get(i).user).append(",\"t\":").append(MiniJson.quote(w.get(i).text)).append('}');
        }
        return b.append(']').toString();
    }

    static List<VeloGemini.Turn> historyFromJson(String json) {
        List<VeloGemini.Turn> out = new ArrayList<VeloGemini.Turn>();
        List<Object> arr = MiniJson.arr(MiniJson.parse(json));
        if (arr == null) {
            return out;
        }
        for (Object o : arr) {
            String t = MiniJson.str(MiniJson.get(o, "t"));
            if (t != null && !t.isEmpty()) {
                out.add(new VeloGemini.Turn(Boolean.TRUE.equals(MiniJson.get(o, "u")), t));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ preferences

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Chosen answer style (0 = Balanced, 1 = Concise, 2 = Detailed, 3 = Witty). */
    public static int getAnswerStyle(Context ctx) {
        return sanitizeStyle(prefs(ctx).getInt(KEY_STYLE, STYLE_BALANCED));
    }

    public static void setAnswerStyle(Context ctx, int style) {
        prefs(ctx).edit().putInt(KEY_STYLE, sanitizeStyle(style)).apply();
    }

    public static String getAnswerStyleLabel(Context ctx) {
        return STYLE_LABELS[getAnswerStyle(ctx)];
    }

    /** After a spoken answer, listen again (until silence, "thôi" or a tap). */
    public static boolean isContinuous(Context ctx) {
        return prefs(ctx).getBoolean(KEY_CONTINUOUS, true);
    }

    public static void setContinuous(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_CONTINUOUS, on).apply();
    }

    /** Read answers aloud when the question was spoken. */
    public static boolean isAutoSpeak(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_SPEAK, true);
    }

    public static void setAutoSpeak(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_AUTO_SPEAK, on).apply();
    }

    /** Let Velo search the web and live data APIs for fresh facts. */
    public static boolean isWebSearch(Context ctx) {
        return prefs(ctx).getBoolean(KEY_WEB, true);
    }

    public static void setWebSearch(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_WEB, on).apply();
    }

    /** 1.3.4: "Cho trợ lý dùng vị trí": off until the user turns it on. */
    public static boolean isLocationOn(Context ctx) {
        return prefs(ctx).getBoolean(KEY_LOCATION, false);
    }

    public static void setLocationOn(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_LOCATION, on).apply();
    }

    static void saveHistory(Context ctx, List<VeloGemini.Turn> turns) {
        if (turns.isEmpty()) {
            clearHistory(ctx);
            return;
        }
        prefs(ctx).edit().putString(KEY_HISTORY, historyToJson(turns))
                .putLong(KEY_HISTORY_AT, System.currentTimeMillis()).apply();
    }

    static List<VeloGemini.Turn> loadHistory(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (System.currentTimeMillis() - p.getLong(KEY_HISTORY_AT, 0L) > HISTORY_TTL_MS) {
            return new ArrayList<VeloGemini.Turn>();
        }
        return historyFromJson(p.getString(KEY_HISTORY, "[]"));
    }

    static void clearHistory(Context ctx) {
        prefs(ctx).edit().remove(KEY_HISTORY).remove(KEY_HISTORY_AT).apply();
    }

    /** Settings line under "Trợ lý Velo". */
    public static String statusLine(Context ctx) {
        StringBuilder b = new StringBuilder();
        if (isVoiceServiceActive(ctx)) {
            b.append("Đang là trợ lý mặc định");
        } else if (isDefaultAssistant(ctx)) {
            b.append("Đang là trợ lý mặc định (chọn lại 1 lần để tắt vòng sáng hệ thống)");
        } else {
            b.append("Giữ nút Home/nguồn để gọi khi đặt làm trợ lý mặc định");
        }
        b.append(" • Chế độ: ").append(getAnswerStyleLabel(ctx))
                .append(isMaleVoiceForStyle(getAnswerStyle(ctx)) ? " (Giọng nam)" : " (Giọng nữ)");
        if (!VeloGemini.isConnected(ctx)) {
            b.append(" • Cần key Gemini");
        }
        return b.toString();
    }

    /**
     * True when Android has bound {@link VeloVoiceInteractionService} as the active voice interaction service
     * (so SystemUI never shows the legacy white AssistOrbView circle).
     */
    public static boolean isVoiceServiceActive(Context ctx) {
        try {
            if (VoiceInteractionService.isActiveService(ctx,
                    new ComponentName(ctx, VeloVoiceInteractionService.class))) {
                return true;
            }
        } catch (RuntimeException e) {
            VeloLog.i("VeloAssistant", "isActiveService check: " + e.getMessage());
        }
        try {
            String vi = android.provider.Settings.Secure.getString(ctx.getContentResolver(),
                    "voice_interaction_service");
            return vi != null && vi.startsWith(ctx.getPackageName() + "/");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** True when Velo holds the system assistant role (Android 10+; unknown before). */
    public static boolean isDefaultAssistant(Context ctx) {
        if (isVoiceServiceActive(ctx)) {
            return true;
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try {
                android.app.role.RoleManager rm = ctx.getSystemService(android.app.role.RoleManager.class);
                return rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_ASSISTANT)
                        && rm.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT);
            } catch (RuntimeException e) {
                return false;
            }
        }
        try {
            String s = android.provider.Settings.Secure.getString(ctx.getContentResolver(), "assistant");
            return s != null && s.startsWith(ctx.getPackageName() + "/");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Opens the system page where the digital assistant app is chosen. */
    public static void openAssistantSettings(Context ctx) {
        String[] actions = {"android.settings.VOICE_INPUT_SETTINGS",
                "android.settings.MANAGE_DEFAULT_APPS_SETTINGS", "android.settings.SETTINGS"};
        for (String a : actions) {
            try {
                android.content.Intent i = new android.content.Intent(a);
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                if (i.resolveActivity(ctx.getPackageManager()) != null) {
                    ctx.startActivity(i);
                    android.widget.Toast.makeText(ctx, "Chọn \"Ứng dụng trợ lý kỹ thuật số\" › Velo",
                            android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
            } catch (RuntimeException e) {
                VeloLog.w("VeloAssistant", "assistant settings " + a, e);
            }
        }
    }
}
