# Changelog

## v1.3.2 (2026-12-18)

**Tương thích tuyệt đối với ứng dụng Ngân hàng, VNeID & Google Play Protect**
- Gỡ bỏ hoàn toàn dịch vụ Trợ năng (`BIND_ACCESSIBILITY_SERVICE` / `VeloAssistantHands`) khỏi gói ứng dụng `com.velo.browser`, chấm dứt triệt để tình trạng các ứng dụng ngân hàng (LPBank Plus, Vietcombank, MB, BIDV, Techcombank, ACB...), VNeID và khóa *Cài đặt bị hạn chế* của Android 13+ chặn hoặc cảnh báo khi cài đặt Velo.
- Nâng cấp luồng nhắn tin của Trợ lý Velo sang cơ chế mở thẳng hội thoại bằng liên kết sâu theo số điện thoại danh bạ khớp chính xác 1-1 (`WhatsApp`, `Telegram`, `Zalo`, `Viber` kèm tự động điền sẵn nội dung hoặc chép nhanh vào bộ nhớ tạm) và chia sẻ trực tiếp (`Intent.ACTION_SEND`) cho nhóm chat / Messenger — an toàn, không cần quyền Trợ năng.

**Cuộn trang & kéo vuốt mượt 60/120fps (xoá bỏ giật lag)**
- Mở khóa đường cuộn phần cứng GPU của bộ máy WebView trên mọi trang web: chuyển các bộ lắng nghe chạm đầu tài liệu của lớp chống bắt cú chạm (`VeloPlayerGuard`) sang chế độ thụ động (`passive: true`), gộp sự kiện `pointerdown`/`touchstart` trùng lặp và bỏ kiểm tra DOM đồng bộ trên các trang không có trình phát video.
- Tách bạch luồng cuộn thanh công cụ: bỏ gọi cầu nối JNI trùng lặp cho cuộn trang chính trong `BARS_SCROLL_JS`, chặn khung mã nguồn `<pre>/<code>` nhỏ làm ẩn nhầm thanh địa chỉ, đệm `scrollHeight` theo khung thời gian để tránh ép tính lại bố cục mỗi 16ms, và chuẩn bị sẵn kích thước khung trang ngay khi chuyển tab / hiển thị trang.
- Khắc phục giật khung hình đầu khi mở bảng chọn & tua video: bỏ cấp phát lớp đệm phần cứng toàn màn hình đè lên WebView sống khi mở `VeloSheet`, neo lại tọa độ chạm khi bắt đầu kéo đóng thẻ để không bị giật nhảy, dịch chuyển tức thì vùng nhận diện khung nhúng theo độ cuộn để không cướp cú vuốt ngang, và vẽ ảnh xem trước thanh tua bằng `TileCropDrawable` không cấp phát `Bitmap` mới mỗi bước kéo.

**Chuẩn hoá hiển thị đa màn hình, tràn viền & độ tương phản Sáng / Tối / Ẩn danh**
- Không còn tràn chữ hoặc cắt nút đóng (`✕`) trên màn hình hẹp `≤ 360dp` / cỡ chữ lớn ở Trình chuyển tab, không cắt mép trên huy hiệu công cụ và không đẩy tiêu đề trang ra khỏi màn hình khi xoay ngang trong menu `⋮`, Dấu trang, Lịch sử và Trợ lý Velo (đồng thời bỏ cắt viền trái quả cầu giọng nói).
- Nâng chuẩn độ tương phản chữ và biểu tượng trên nền nhấn tối/ẩn danh (`Đọc to trang`, bảng điều khiển nhạc nền Đảo động, nút chính của `VeloSheet`, thanh Tìm trong trang và gợi ý địa chỉ khi đổi giao diện hệ thống); căn khoảng hở động cho thanh Đọc to, viên thuốc Chỉnh âm và thông báo Cài đặt phía trên thanh điều hướng 3 nút Android 15/16, đồng bộ tràn viền lớp mờ trình phát video qua vùng khuyết camera và chủ đề tối đồng nhất cho Chế độ đọc ẩn danh.

**Tối ưu pin sâu khi xem video, duyệt web & chờ nền**
- Tự động trả lại thời gian tắt màn hình hệ thống (`FLAG_KEEP_SCREEN_ON`) ngay khi video toàn màn hình (cả trình phát Web và trình phát riêng) tạm dừng hoặc phát xong; đóng băng toàn bộ tiến trình dựng trang, bộ đếm JS và vòng hỏi trạng thái `FullscreenVideoLayer` khi khóa máy lúc video đang tạm dừng.
- Thay vòng lặp hỏi âm lượng mỗi 1,8 giây của bộ xử lý âm thanh `VeloAudioDsp` bằng bộ nhận sự kiện `VOLUME_CHANGED_ACTION` tức thì (0 lần đánh thức luồng chính khi không bấm phím âm lượng).
- Bổ sung cơ chế tự nghỉ sau 20 giây không tương tác và khi mất tiêu điểm cửa sổ cho `SettingsMirror`, quả cầu `VeloAssistantFx.Orb`, dừng hẳn bộ canh hiệu ứng `warpWatch` của Trang tab mới khi tắt màn hình và tạm ngưng quét DOM video trên các tab đang ẩn để màn hình LTPO hạ nhịp làm tươi về mức tiết kiệm pin tối đa.
