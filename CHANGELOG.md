# Changelog

## v1.2.0 (2026-12-14)

**Trình phát video: xem nổi (PiP) và xoay màn hình**
- Sửa lỗi hiển thị khi từ trình phát toàn màn hình ra xem nổi (PiP) rồi quay lại: thanh trạng thái / thanh điều hướng không còn đè lên video, trình phát giữ đúng toàn màn hình.
- Đóng cửa sổ nổi bằng nút X rồi mở lại ứng dụng: trình phát vẫn ẩn thanh hệ thống như trước.
- Khi trang tự thoát toàn màn hình lúc vào PiP, mở lại cửa sổ không còn xoay ngang rồi giật về dọc; nền trang không còn bị đen.
- Xoay ngang/dọc khi đang xem: video dọc không bị xoay ngang trước rồi mới về dọc; thanh hệ thống và khoảng tránh tai thỏ cập nhật đúng theo chiều màn hình.
- Trình phát của trang tự tính lại khung video sau khi rời PiP (không còn video tràn hoặc lệch khung).
- Nút điều khiển riêng của trang không còn lộ dưới bộ điều khiển Velo, kể cả với trình phát lạ và trình phát nhúng trong khung; phụ đề vẫn hiện. Cửa sổ nổi chỉ còn hình.
- Video không còn đứng hình khi từ toàn màn hình ra xem nổi (YouTube và các web phim): trang giữ nguyên khổ màn hình và chỉ thu nhỏ hình vào cửa sổ nổi, thay vì bị co còn khoảng 200 điểm ảnh khiến trình phát tự dừng; cửa sổ nổi đầy hình, không viền đen.
- Trang tự dừng hoặc tự thoát toàn màn hình lúc thu nhỏ / mở lại cửa sổ nổi: video được phát tiếp (trừ khi bạn bấm dừng); mở lại không còn đi qua màn ngang rồi xoay về dọc với video nằm giữa.
- Nút phát/tạm dừng/tua 10 giây trên cửa sổ nổi điều khiển được cả trình phát nhúng trong khung.
- Quay lại từ cửa sổ nổi: trang về đúng chỗ đang đọc trước khi mở toàn màn hình, không còn nhảy về đầu trang với video nằm giữa.
- Video dọc mở cửa sổ nổi dọc đúng tỉ lệ; viên địa chỉ trang không còn nổi đè lên video toàn màn hình và cửa sổ nổi.

**Bảng tua gọn theo phong cách Velo**
- Vuốt để tua hiện một viên nhỏ một dòng: khoảng tua màu nhấn, thời điểm sẽ tới và độ dài (`+30 giây  05:23 / 20:10`), chữ số cố định bề rộng nên không nhảy khi vuốt. Áp dụng cả toàn màn hình lẫn video trong trang (kèm vạch tiến độ mảnh).
- Các nhãn chạm 2 lần, xem 2×, độ sáng/âm lượng cùng kiểu viên bo tròn; bảng tốc độ vừa màn hình dọc; hàng nút dưới cách xa vùng vuốt điều hướng khi xem dọc.

**Hỏi Gemini**
- Bàn phím không còn đè khung chat: khung trả lời tự co lại vừa phần trên bàn phím và luôn cuộn tới câu mới nhất; gửi câu hỏi xong bàn phím tự hạ để đọc trả lời.
- Ô nhập không còn mất con trỏ khi câu trả lời đang chạy chữ.

**Đọc to bằng Google TTS**
- Tốc độ 1× giờ bằng nhịp nói tự nhiên của người (giọng Google trước đây đọc chậm hơn khoảng 20%), giữ nguyên cao độ giọng và nhịp ngắt nghỉ.
- Sửa lỗi tạm dừng trước khi câu đầu bắt đầu thì lúc tiếp tục bị đọc sai tốc độ.
