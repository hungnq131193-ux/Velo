# Changelog

## v1.2.3 (2026-12-15)

**Trợ lý Velo: trình duyệt kiêm trợ lý ảo cá nhân**
- Trò chuyện bằng giọng nói hoặc gõ phím trong một thẻ cực quang nổi trên màn hình. Chạm **quả cầu Velo** để nói: quả cầu phập phồng theo giọng, sóng âm và chữ hiện ngay khi bạn nói; khi suy nghĩ ánh sáng xoáy nhanh, khi trả lời quả cầu nhịp theo giọng đọc.
- Câu hỏi bằng giọng nói được trả lời ngắn gọn như nói chuyện và **đọc to** (giọng Google tự nhiên miễn phí). Bật **Trò chuyện liên tục**: Velo trả lời xong tự nghe tiếp, im lặng hoặc nói "thôi" để dừng; chạm quả cầu để ngắt lời.
- Trả lời bằng Gemini với key của bạn (tự động quét đủ mọi trang danh sách mô hình và ưu tiên **Gemini 4 Hydrogen** `gemini-4-hydrogen` với chế độ suy luận tốc độ cao `thinkingLevel: low`, luồng mạng độc lập không nghẽn, tự ngắt socket và chuyển sang mô hình dự phòng tức thì khi quá tải), hiện chữ dần theo luồng, nhớ cuộc trò chuyện trên máy; nút cuộc trò chuyện mới, đọc, chép, chia sẻ từng câu trả lời.
- **Trợ lý thông minh, không trả lời bừa:** đi thẳng vào đáp án ngay câu đầu tiên, nhiệt độ suy luận thấp chống bịa số liệu/điện thoại/địa chỉ (khi thiếu dữ liệu xác thực sẽ nói rõ thay vì đoán mò), đọc trực tiếp trạng thái thật của máy lúc hỏi (pin, nhiệt độ pin, sạc, bộ nhớ trống, RAM trống, mạng Wi-Fi/di động, âm lượng, độ sáng, chế độ máy bay, Không làm phiền) và tự động tra cứu web bổ sung khi gặp thông tin mới.
- **4 chế độ cá tính & tự động khớp giọng Nam/Nữ:** **Chuẩn mực** *(Giọng nữ thanh lịch — điềm đạm, rõ trọng tâm)*, **Dễ thương** *(Giọng nữ em gái ngọt ngào — xưng em gọi anh, nũng nịu quấn quýt)*, **Giang hồ** *(Giọng nam bụi đời — xưng tao gọi mày, ngang tàng, sẵn sàng bật lại chửi lộn tay đôi với chủ nhân)* và **Cà khịa** *(Giọng nam lầy lội — tự luyến, châm chọc mặn mòi kiểu hài Châu Tinh Trì)*; dù ở cá tính nào mọi số liệu và thao tác máy vẫn chính xác 100%. Đổi ngay ở thanh dưới khung trợ lý, trong *Cài đặt › Phong cách trả lời*, hoặc nói *"đổi sang chế độ dễ thương"*, *"bật chế độ giang hồ"*, *"chế độ cà khịa"*.
- **Tìm kiếm web đa nguồn & dữ liệu trực tuyến Việt Nam:** kết hợp tìm kiếm DuckDuckGo khu vực Việt Nam + đọc sâu toàn văn các bài viết đầu + Wikipedia tiếng Việt + nguồn dữ liệu trực tuyến (thời tiết & dự báo 3 ngày Open-Meteo, giá vàng SJC/DOJI/PNJ/thế giới, giá xăng dầu Petrolimex vùng 1 & 2, tỷ giá ngoại tệ, chỉ số VNINDEX & cổ phiếu Việt Nam, giá Bitcoin/tiền số), kèm thẻ nguồn `[1] [2]` bấm mở được. Nói *"tìm kiếm …"* trả lời ngay trong trợ lý thay vì đẩy sang tab trình duyệt.
- **Gọi điện, nhắn tin thay bạn:** "gọi điện cho mẹ", "gọi 0912 345 678" → thẻ gọi đếm ngược 3 giây (Hủy / Gọi ngay) rồi tự bấm gọi; trùng tên thì hỏi lại gọi ai. "Nhắn tin cho Lan là 5 phút nữa mình tới" hoặc "soạn tin xin nghỉ phép gửi sếp Hùng" → Velo soạn nội dung, hiện thẻ sửa được, hỏi "Gửi nhé?" rồi tự gửi SMS.
- **Nhắn qua Zalo, Telegram, Messenger, WhatsApp, Viber:** "mở Telegram và nhắn alo cho nhóm Honor Việt Nam" → Velo soạn tin, hỏi lại, mở ứng dụng; bật "Velo tự bấm gửi" (Trợ năng) để Velo tự tìm đúng người/nhóm và bấm Gửi.
- **Mỗi lần gọi trợ lý là một cuộc trò chuyện mới & bỏ hẳn vòng sáng trắng tròn của hệ thống:** gọi bằng nút nguồn luôn mở khung trống, đoạn cũ tự xóa sau 10 phút; quả cầu giọng nói nằm bên trái, ô nhập chữ bên phải; tích hợp `VoiceInteractionService` gốc của Android giúp gọi trợ lý trực tiếp không còn hiện vòng tròn sáng trắng của hệ thống.
- **Mở đúng ứng dụng:** "mở Zalo / Shopee / Facebook" mở app trên máy (chỉ mở web khi máy chưa cài hoặc bạn nói "trang", "trên web"); cả danh bạ, tin nhắn, máy ảnh, thư viện ảnh, lịch, máy tính.
- **Việc trên máy khác:** chỉ đường, mở cài đặt Wi-Fi / Bluetooth / dữ liệu / âm thanh…, tăng giảm hoặc tắt âm lượng, chụp ảnh, quay video, tìm kiếm, phát nhạc YouTube, báo thức, hẹn giờ, đèn pin.
- **Đọc web thay bạn:** "tổng hợp tin tức hôm nay", "tin thể thao mới nhất", "VnExpress có gì mới", "tin về giá vàng" → Velo đọc ngay VnExpress, Tuổi Trẻ, Thanh Niên, Dân trí (hoặc Google Tin tức theo chủ đề) rồi tóm tắt, gộp tin trùng, ghi nguồn [1] [2] bấm mở được. Đưa địa chỉ trang hoặc nói "trang này", "video này" để Velo đọc trang đó hay trang đang mở trong Velo.
- **Gọi như trợ lý Google**: đặt Velo làm *Ứng dụng trợ lý kỹ thuật số* (Cài đặt › Tài khoản › Đặt Velo làm trợ lý mặc định) rồi giữ nút Home / nút nguồn hoặc vuốt góc màn hình ở bất kỳ ứng dụng nào. Thêm: quả cầu trên trang Tab mới, mục **Trợ lý Velo** trong menu, ô **Trợ lý Velo** trong Cài đặt nhanh, lối tắt khi giữ biểu tượng Velo và nút thêm ra màn hình chính.

**Gọi bằng nút nguồn mượt hơn**
- Ánh sáng cực quang chạy từ cạnh dưới vòng quanh viền màn hình rồi thở theo giọng nói khi đang nghe; thẻ trợ lý nổi lên kiểu lò xo mềm, quả cầu nở ra. Hoạt ảnh chờ khung hình đầu tiên nên không còn giật, việc nặng (nghe, tải bộ lọc quảng cáo) chạy sau khi thẻ đã lên.

**Giọng đọc**
- Chỉ còn Giọng nữ, Giọng nam và Giọng Google; giọng nữ, nam đổi sang giọng ấm và mượt hơn. Trợ lý không hiện tên mô hình AI.

**Hỏi về trang: giao diện mới**
- Hỏi đáp về trang và tóm tắt video YouTube dùng chung giao diện chat với Trợ lý Velo: bong bóng câu hỏi, câu trả lời hiện dần, nút gợi ý (Tóm tắt, Số liệu chính, Giải thích dễ hiểu, Có đáng tin?, Dịch & tóm tắt), hỏi bằng giọng nói, mốc [mm:ss] vẫn bấm để tua video.

**Âm thanh Velo: phòng chỉnh âm mới**
- Quả cầu âm thanh nhịp khi Engine đang chạy, công tắc phát sáng, dòng trạng thái (chế độ, độ trầm, vòm, hồ sơ loa).
- 4 thẻ trượt: **Cân bằng** (thẻ chế độ có đường cong xem trước, bộ cân bằng cực quang: kéo thẳng điểm sáng trên đường cong, bong bóng hiện dB, đường cong chuyển mượt khi đổi chế độ, nét đứt là âm thanh thực tế sau Engine), **Âm trầm** (đồng hồ độ trầm, các ô Engine, tốc độ xung kích), **Không gian** (vòm 3D, thẻ chế độ Rộng / Phim / Gần, cường độ, chi tiết), **Tinh chỉnh** (hồ sơ loa, pre-gain, khôi phục).
- Mượt hơn khi kéo: hình cập nhật ngay, DSP áp dụng tối đa mỗi 70 ms và giá trị cuối khi thả tay; không vẽ lại cả bảng mỗi lần chạm.

**Video & Hiển thị**
- **Dừng video nhạy ngay từ lần chạm đầu tiên:** gỡ bỏ hoàn toàn kẹt cờ bảo vệ phát nền/PiP khi mở thẻ nổi hoặc rời màn hình tạm thời, tách riêng vùng chạm nút điều khiển trình phát khỏi cử chỉ giữ 2× / vuốt tua, và nhận diện chuẩn video chính trong khung toàn màn hình nhiều lớp.
- **Chuẩn hóa hiệu ứng & hiển thị:** khử triệt để hiện tượng lưu hậu xử lý `ViewPropertyAnimator` làm ẩn nhầm thanh tiến trình / bảng điều khiển, tự động đệm vùng thanh điều hướng cạnh đáy và cuộn mượt cho bảng chọn chế độ trên Android 15+, cập nhật dải màu chữ cực quang theo nội dung động và gộp nhịp cuộn luồng chữ AI mượt 60 fps.
