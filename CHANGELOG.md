# Changelog

## v1.1.8 (2026-12-14)

**Trợ lý Gemini** (dùng key Gemini miễn phí của chính bạn)
- Menu ⋮ → **Hỏi Gemini** trên trang bất kỳ: tóm tắt trang, hỏi đáp về nội dung trang, gợi ý nhanh (Số liệu chính, Giải thích dễ hiểu, Có đáng tin?, Dịch & tóm tắt). Câu trả lời hiện dần theo thời gian thực, có nút Đọc to / Sao chép / Chia sẻ.
- Trên YouTube: **Tóm tắt video** kèm mốc thời gian; chạm vào mốc `[mm:ss]` là video tua tới đó.
- Kết nối một lần: Cài đặt → Tài khoản & bảo mật → **Trợ lý Gemini** → Mở trang cấp key của Google (`aistudio.google.com`), tạo key, bấm sao chép rồi quay lại Velo, Velo tự nhận key (hoặc dán tay). Key được kiểm tra trước khi lưu, lưu mã hoá trong kho khoá của máy và xoá khỏi bộ nhớ tạm.
- Velo tự chọn mô hình Gemini miễn phí đang có; một mô hình hết lượt thì tự chuyển mô hình khác. Câu hỏi vừa hỏi được nhớ tạm, hỏi lại không tốn lượt.
- Chưa có key: có thể gửi trang sang ứng dụng Gemini (hoặc gemini.google.com).
- Riêng tư: không chạy trong tab ẩn danh, không gửi trang ngân hàng, thanh toán, đăng nhập, trang nội bộ. Chỉ gửi khi bạn bấm.
- Bài viết dài có gợi ý "Tóm tắt bằng Gemini?" trên thẻ trang khi đã kết nối.

**Đọc to: giọng Gemini miền Bắc + Google TTS miễn phí không giới hạn**
- **Giọng Gemini miền Bắc & đa ngôn ngữ** (khi đã kết nối key Gemini): chọn **Nữ miền Bắc** hoặc **Nam miền Bắc**, định hướng phát âm chuẩn giọng Bắc (Hà Nội) tròn vành rõ chữ cho tiếng Việt và phát âm bản xứ chuẩn cho tiếng các nước (Anh, Nhật, Hàn, Trung, Pháp, Đức, Tây Ban Nha, Nga, Thái…); câu tiếng Việt xen cụm tiếng Anh tự chuyển ngữ điệu mượt. Câu đầu ngắn để bắt đầu sớm, đoạn kế chuẩn bị sẵn để đọc liền. Tốc độ 1× / 1,25× / 1,5× / 0,8×.
- **Google TTS tự nhiên, miễn phí không giới hạn** (mặc định khi chưa có key, khi chọn giọng Google, hoặc khi Gemini hết lượt miễn phí): ưu tiên giọng mạng WaveNet/Neural2 tự nhiên của Dịch vụ lời nói Google trên máy kèm bộ đọc Google Neural dự phòng 3 máy chủ — hoàn toàn miễn phí, không cần key, không giới hạn lượt đọc cho hơn 50 ngôn ngữ. Tự chuẩn hoá chữ viết tắt/ký hiệu tiếng Việt, giữ trọn câu và mệnh đề, cắt khoảng lặng thừa để ngắt nghỉ đúng nhịp dấu phẩy, hết câu, tiêu đề và chuyển đoạn như người đọc thật.
- **Dự phòng ngoại tuyến & riêng tư:** khi mất mạng, Velo tự chuyển sang bộ đọc Google cài sẵn trên máy để không bị đứt quãng. Tab ẩn danh và trang ngân hàng/đăng nhập luôn chỉ đọc ngoại tuyến trên máy (văn bản không rời khỏi máy).
- Menu ⋮ → **Đọc to trang**: đọc ngay trang đang xem, thanh điều khiển nổi phía dưới có tạm dừng/đọc tiếp, tốc độ, đổi nhanh Nữ Bắc / Nam Bắc / Google, nút dừng.

**Tải video**
- YouTube: hỗ trợ đầy đủ video thường và video dọc Shorts tới 1080p, tự động cập nhật khi chuyển video trong trang. Bổ sung luồng `IOS_PRODUCER` và sửa bộ giải mã luồng `TVHTML5` chuẩn 8 chữ số (`tv-player-ias-tcl`), giải mã cả chữ ký và tham số `n` trên luồng trực tiếp lẫn luồng mã hoá, hỗ trợ đầy đủ tài khoản kênh phụ và gửi yêu cầu qua phiên trình duyệt đang mở, lưu đệm bộ giải để lần tải sau gần như tức thì. Chưa đăng nhập khi mạng bị hỏi xác minh thì có nút đăng nhập nhanh ngay trên trang.
- Menu ⋮ có thêm nút **Tải video** bên cạnh biểu tượng trên thanh địa chỉ và thanh nổi của khung phát.
- Trang có nhiều video (quảng cáo đầu phim và phim chính, nhiều chất lượng): luôn giữ đầy đủ luồng HLS sau quảng cáo MP4 để **chọn đúng video cần tải**; luồng HLS ngụy trang dưới đuôi tệp thường được tự nhận diện và ghép chuẩn, máy chủ chặn tải theo đoạn Range được tự thử lại bằng luồng thẳng.
- HLS: tải cả **âm thanh tách riêng** (trước đây video tải về bị câm), hỗ trợ phân đoạn theo khoảng byte, gỡ phần "ảnh giả" ở đầu phân đoạn mà một số trang phim dùng để chặn tải. Video HLS được ghép thành **MP4** để mở được trong thư viện ảnh; máy không ghép được thì giữ tệp gốc.
- Máy chủ video từ chối (403): tự thử lại theo cách trình phát của trang gửi yêu cầu; cookie chỉ gửi cho đúng máy chủ video.
- Trang phát dạng DASH (`.mpd`) báo rõ chưa hỗ trợ thay vì lưu ra tệp hỏng. Lỗi tải báo rõ nguyên nhân (bị chặn, link hết hạn, mất mạng).
