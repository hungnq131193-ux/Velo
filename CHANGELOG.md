# Changelog

## v1.1.7 (2026-12-13)

**Hiệu ứng sáng tạo** (Cài đặt → Giao diện → "Hiệu ứng sáng tạo", mặc định bật; chỉ chạy khi chuyển động ở mức Đầy đủ, tắt là trở về đúng như 1.1.6)
- **Xòe bài:** mở trình chuyển tab, các thẻ hiện ra như một nắm bài xòe hình quạt ở cuối màn hình, rồi lần lượt được chia từng lá về đúng chỗ (khoảng 1 giây). Chạm/vuốt một thẻ giữa chừng thì thẻ đó về chỗ ngay. Vuốt thẻ sang ngang, thẻ nghiêng theo ngón tay như rút một lá bài.
- **Vụn giấy:** đóng tab (vuốt hoặc nút ×), thẻ vỡ thành 42 mảnh bay ra theo hướng vuốt rồi tan, lưới khép lại ngay khi mảnh còn đang bay. Trong ẩn danh, thẻ tan thành "vệt ma" bay lên như khói.
- **Vệ tinh chặn quảng cáo:** kéo để làm mới, quanh lõi sáng có các chấm khiên quay quanh — mỗi chấm là một quảng cáo/trình theo dõi đã chặn trên trang này (tối đa 12). Thả tay, các chấm xoáy vào lõi và hiện "Đã chặn N quảng cáo".
- **Vệt mực:** viền tiến trình tải trên thanh địa chỉ có giọt mực đuổi theo đầu sáng; trang càng nhiều quảng cáo bị chặn, màu mực càng ngả tím.
- **Ô tìm kiếm co giãn:** chạm thanh địa chỉ, chính viên thuốc đó giãn ra thành ô tìm kiếm (nảy nhẹ như chất lỏng), các gợi ý rơi xuống lần lượt.
- **Nhật thực ẩn danh:** mở tab ẩn danh, bóng tối khép lại từ mép màn hình kèm quầng sáng tím, rồi màn hình ẩn danh mở ra từ giữa. Trang chủ ẩn danh có sao tím lấp lánh.
- **Trang chủ nghiêng theo máy:** ô lối tắt trôi nhẹ theo độ nghiêng của điện thoại, chữ VELO và bầu trời sao trôi ngược lại tạo chiều sâu. Cảm biến chỉ bật khi trang chủ đang hiện. Thêm **đồng hồ kim** nhỏ góc trên (vẽ lại mỗi phút).
- **Nhuộm màu khi đổi chủ đề:** chọn Sáng/Tối, màu mới loang ra từ chỗ bạn chạm như mực nhỏ vào nước, viền gợn sóng.
- **Tải xong:** thông báo tải xuống có vòng năng lượng quanh logo Velo chạy theo phần trăm; tải xong khi đang mở Velo thì có pháo giấy bay lên từ nút menu kèm hai nhịp rung nhẹ.

**Sửa lỗi**
- YouTube Shorts: vuốt sang Short mới không còn bị phát tốc độ 2×. Nguyên nhân: tính năng "giữ ngón tay trên video = 2×" không thấy cú vuốt (ngón tay nằm trên lớp nút của Shorts, ngoài khung video) nên tự bật 2× sau 0,4 giây và không bao giờ tắt; trình phát dùng lại cho Short tiếp theo nên vẫn 2×. Giờ: ngón tay di chuyển là không bật 2×, nhấc tay ở bất kỳ đâu là trả tốc độ, vuốt dọc khi đang 2× là tắt, video nạp đoạn mới thì trả tốc độ trước, rời app cũng trả. Trên Shorts không dùng giữ-để-2× nữa (YouTube có sẵn).
- Tốc độ chọn bằng nút tốc độ / menu chỉ áp dụng cho video của trang đang xem, không còn tự "dính" sang video kế tiếp (Short tiếp theo, trang chuyển nội bộ).
- Đọc tiếp: gõ địa chỉ mới trên một trang đang đọc dở không còn làm mất chỗ đang đọc của trang cũ, và trang mới không bị cuộn nhầm tới vị trí của trang cũ. Trang chuyển nội bộ (trang một-trang) và tab vừa đóng cũng giữ chỗ đọc.
- Trình chuyển tab: đóng liên tiếp nhiều tab thật nhanh không còn có thể đóng nhầm tab bên cạnh; chạm × hai lần chỉ đóng một tab.
- Mở ẩn danh lần đầu ở giao diện Sáng không còn nháy màn hình trắng.
- Bộ đếm quảng cáo đã chặn theo trang không còn đếm thiếu khi trang tải nhiều thứ cùng lúc.
- Xem tiếp: nhận đúng video YouTube có tham số khác đứng trước `v=` trong địa chỉ.
