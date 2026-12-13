# Changelog

## v1.1.6 (2026-12-13)

**Tự dọn bộ nhớ đệm thông minh**
- Khi Velo chạy nền (tối đa 12 giờ một lần), Velo tự dọn: tệp tạm của lượt tải dở, gói cập nhật đã cài; làm trống bộ nhớ đệm trang khi vượt giới hạn. Giới hạn tự co giãn theo dung lượng trống của máy: 48 MB khi máy gần đầy, 128 MB, tối đa 256 MB khi còn rộng.
- Dữ liệu lớn (từ 25 MB) của trang đã 45 ngày không mở cũng được xoá. Không bao giờ đụng tới đăng nhập (cookie), tab đang mở, dấu trang, lối tắt trang chủ, Google và YouTube. Lịch sử phải đủ dài (trên 45 ngày) thì Velo mới xét trang nào lâu không dùng, nên xoá lịch sử không làm mất dữ liệu trang.
- Không dọn khi đang phát nhạc/video chạy nền.
- Cài đặt → Tải xuống & ứng dụng → **Bộ nhớ đệm**: bình chất lỏng cho thấy bộ nhớ đệm so với giới hạn (xanh → vàng → đỏ), sóng sánh và bọt nổi lên khi mức thay đổi. Nút **Dọn ngay** rút cạn bình, bắn pháo sáng và báo dung lượng đã giải phóng. Có công tắc "Tự dọn thông minh".

**Nhớ theo từng trang**
- Thẻ trang trong menu có thêm **Cỡ chữ** (A− / % / A+, chạm số % để về mặc định): mỗi trang giữ cỡ chữ riêng.
- **Tối trang** giờ cũng theo từng trang: bật/tắt cho riêng trang đó, các trang khác vẫn theo "Làm tối trang web" trong Cài đặt. Bản máy tính và Tự dịch vẫn được nhớ như trước.

**Đọc tiếp**
- Velo nhớ bạn đã đọc tới đâu trên mỗi trang. Mở lại trang (tab vừa ngủ dậy, mở lại ứng dụng, mở từ lịch sử) là cuộn tới đúng chỗ đó, kèm nút "Về đầu trang" vài giây. Không áp dụng cho tab ẩn danh.

**Xem tiếp**
- Trang chủ có hàng thẻ **Xem tiếp**: video đã xem dở (từ 3 phút trở lên, đã xem quá 30 giây) với tên, trang, thời gian còn lại và thanh tiến độ. Chạm để xem tiếp (YouTube mở đúng giây đã dừng), giữ để bỏ khỏi danh sách. Xem hết hoặc sau 14 ngày thì tự biến mất. Không ghi video tắt tiếng tự phát và tab ẩn danh.

**Tìm tab**
- Lưới tab có ô **Tìm tab** (từ 4 tab): gõ tên hoặc địa chỉ, không dấu cũng được, các thẻ không khớp ẩn đi ngay. Giữ nút số tab → "Tìm tab" để mở thẳng ô tìm.

**Tab tự ngủ**
- Tab không dùng 30 phút sẽ nhả bộ nhớ (giữ lịch sử và chỗ đang đọc), mở lại là tải tiếp. Tab đang tải hoặc đang phát nhạc/video không ngủ. Tắt được trong Cài đặt → Tải xuống & ứng dụng.

**An toàn & nhanh hơn**
- Bản cập nhật trong ứng dụng được kiểm tra mã SHA-256 mà GitHub công bố cho tệp APK; tệp tải về sai lệch sẽ bị từ chối.
- Các trang lớn (Google, YouTube, Facebook, TikTok…) không còn đi qua lớp chuyển tiếp XHR, giữ đường mạng nhanh nhất của WebView; các trang đọc truyện vẫn được xử lý như cũ.

**Giao diện**
- Đảo đọc (khi thanh tự ẩn) có vệt sáng chạy quanh viền cho biết đã đọc tới đâu trên trang, màu theo trang.
- Trình chuyển tab: tab đang ngủ (đã nhả bộ nhớ, sẽ tải lại khi mở) có ảnh xem trước nhạt màu và nhãn mặt trăng "Đang ngủ".

**Sửa lỗi**
- Trình chuyển tab: ảnh xem trước của tab mở lại sau khi khởi động lại ứng dụng giờ được cập nhật bình thường (trước đây đứng yên ở ảnh cũ mãi).
- Đóng một tab nằm bên trái tab đang xem không còn nhảy sang tab khác.
- Biểu tượng trang trên thẻ tab luôn đúng trang đang mở, không còn hiện biểu tượng của trang trước đó sau khi mở lại ứng dụng.
- Ảnh xem trước của tab đã đóng được xóa khỏi máy ngay.

**Xem video**
- Video tự phát không tiếng (quảng cáo, ảnh động, video nền trang) không còn giữ màn hình sáng; chỉ video có tiếng hoặc toàn màn hình mới giữ.

**Tải lên**
- Chọn được nhiều tệp/ảnh một lần khi trang cho phép (ô tải lên "nhiều tệp").

**Nhẹ hơn**
- Hoạt cảnh "tự ẩn thanh" trong Gương Velo dừng khi màn hình Cài đặt chạy nền.
