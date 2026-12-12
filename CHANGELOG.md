# Changelog

## v1.1.4 (2026-12-12)

**Thanh địa chỉ mới "Capsule Bar"**
- Bố cục gọn: [biểu tượng trang · tên miền · chấm vị trí tab] · [số tab | +] · ⋮. Ô địa chỉ rộng hơn, chỉ hiện tên miền (bỏ https, www và đường dẫn).
- Nút **+** mới, ghép đôi với số tab: chạm số để mở trình chuyển tab, chạm **+** để mở tab mới với bàn phím bật sẵn.
- Giữ **+**: menu nhanh gồm tab ẩn danh, mở link vừa sao chép, nhân bản tab hiện tại. Có thể giữ, rê ngón tay tới mục rồi thả để chọn trong một động tác. Bộ nhớ tạm chỉ được đọc khi chọn "Mở link vừa sao chép".
- Biểu tượng trang: favicon của trang, hoặc chữ cái đầu trên nền màu nếu trang không có favicon; chạm để mở thông tin trang. Trang http không an toàn hiện dấu cảnh báo đỏ.
- Chấm vị trí tab dưới tên miền cho biết đang ở tab thứ mấy (từ 2 tab trở lên).
- Tiến trình tải chạy thành viền sáng quanh ô địa chỉ, màu theo màu trang, thay cho thanh 2dp. Riêng chế độ YouTube vẫn dùng thanh tia laser cũ.
- Giữ ô địa chỉ để xem lịch sử Back/Forward của tab, chạm một mục để quay lại trang đó.
- Bỏ nút Home và nút Quay lại khỏi thanh; Quay lại dùng cử chỉ/phím hệ thống. Cài đặt mới "Hiện nút Quay lại trên thanh địa chỉ" để bật lại nút này. Kiểu thanh tách đôi vẫn giữ Quay lại / Tiến tới ở thanh dưới.
- Khi tự ẩn thanh lúc đọc, thanh co lại thành một ô nhỏ "● tên trang · 2/3" thay vì ẩn hẳn; chạm vào ô hoặc vuốt lên để hiện lại thanh.

**Vuốt chuyển tab mượt**
- Trang chạy theo đúng ngón tay, và tab bên cạnh hiện ra ngay bên cạnh khi đang kéo. Hai trang thu nhỏ nhẹ, bo góc trong lúc di chuyển.
- Thả tay: chuyển tab khi đã kéo quá 40% hoặc hất nhanh; trang tiếp đà theo tốc độ ngón tay và dừng đúng chỗ, không nảy (khoảng 0,3 giây).
- Chỉ còn một chuyển động: bỏ hiệu ứng trượt chồng lên nhau ở bản cũ; tab đích được đánh thức trước khi thả tay nên không giật khung hình.
- Nhận cử chỉ sớm hơn (10dp thay vì 24dp); có rung nhẹ khi qua điểm chuyển tab. Vuốt liên tiếp được: vuốt tiếp khi trang chưa dừng sẽ chuyển ngay sang lượt mới.
- Tên miền trên ô địa chỉ trượt theo tab mới, chấm vị trí chạy giữa hai tab.

**Dải tab**
- Vuốt lên từ thanh dưới (hoặc vuốt xuống từ thanh trên) để hiện dải ảnh thu nhỏ của các tab. Rê ngón tay sang ngang để chọn, thả tay để mở. Cả chiều rộng màn hình ứng với toàn bộ danh sách tab nên nhiều tab vẫn chọn được.
- Hất nhanh thì dải tab ở lại để chạm chọn; chạm ra ngoài để đóng.

**Nhẹ**
- Các phần mới tự vẽ trực tiếp, không cấp phát bộ nhớ trong lúc vẽ. Chỉ chạy khung hình khi đang có chuyển động và dừng ngay sau đó.
- Khi tắt hoạt ảnh, đổi tab diễn ra tức thì.
