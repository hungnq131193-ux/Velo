# Changelog

## v1.3.0 (2026-12-18)

**Xoá dữ liệu duyệt web, làm lại cho chuẩn**
- Chọn đúng thứ cần xoá: Lịch sử duyệt web, Cookie và dữ liệu trang, Ảnh và tệp trong bộ nhớ đệm, Tab đang mở, Quyền trang và dữ liệu biểu mẫu. Mỗi mục ghi rõ có bao nhiêu (số trang đã xem, lượt tìm, số trang lưu dữ liệu, dung lượng bộ đệm, số tab); lựa chọn được nhớ cho lần sau.
- Khoảng thời gian cho lịch sử: 1 giờ, 24 giờ, 7 ngày, 4 tuần hoặc Mọi lúc. Lịch sử đã xoá không bị đồng bộ kéo về lại.
- Bộ nhớ đệm giờ xoá được cả khi chưa tab nào tải trang (trước đây chỉ xoá qua tab đang mở). Xoá xong mới báo “Đã xoá: …”.
- Xoá lịch sử “Mọi lúc” cũng xoá “Đọc tiếp”, thẻ “Xem tiếp” trên trang chủ và gợi ý “Mở lại tab vừa đóng”.
- Mở từ: Lịch sử › “Xoá dữ liệu…”, ô “Xoá dữ liệu” trong menu ⋮, hoặc Cài đặt › Chặn quảng cáo & riêng tư.
- Mới: “Xoá dữ liệu khi thoát” (Tắt / Lịch sử / Cookie, đệm / Tất cả). Nếu Android tắt Velo trước khi kịp xoá (vuốt khỏi đa nhiệm), lần mở sau sẽ xoá trước khi tải trang. Tab đang mở luôn được giữ.
- Xoá cookie của một trang giờ xoá hết: cả cookie bảo mật (Secure), cookie đặt cho tên miền chính (ví dụ đăng nhập trên `.example.com` khi đang ở `m.example.com`) và cookie theo đường dẫn; kèm quyền vị trí của trang.
- Mới: “Cookie của trang” trong bảng thông tin trang: xem từng cookie, xoá từng cái, chép hoặc xoá tất cả.

**Thanh công cụ và Magic Capsule mượt hơn**
- Quay lại Velo từ ứng dụng khác hoặc kéo thanh thông báo xuống rồi lên không còn khựng: trước đây mỗi lần như vậy Velo dựng lại toàn bộ thanh và cả trang chủ.
- Quay lại app khi thanh đang tự ẩn: thanh hiện lại đầy đủ, không còn dải trống.
- Trên thanh một dòng, khi trang có video và đang phát tiếng, nút Chỉnh âm trong ô địa chỉ nhường chỗ cho tên trang (Chỉnh âm vẫn ở nút nổi và menu ⋮ › Âm thanh).
- Ô địa chỉ, nút tải lại và số tab chỉ vẽ lại khi thật sự đổi, không còn đo lại cả thanh ở mỗi lần trang báo tiến độ.
- Đảo chiều tay trái giờ áp dụng cho mọi bố cục thanh (cả hai thanh và chế độ YouTube).
- Nút Quay lại trên thanh một dòng đủ 48 dp, đĩa nút bằng nút tab.
- Vuốt thanh công cụ khi chỉ mở 1 tab giờ mở dải tab (trước đây cử chỉ bị nuốt mất); vuốt thẻ đi là về trang Tab mới.
- Đổi tab không còn mờ dần hai lần; kích thước khung trang chỉnh lúc trang đứng yên sau khi đóng Tìm trong trang hoặc ô địa chỉ, không giật ở lần cuộn đầu.
- Trang đã dịch không còn làm thanh công cụ rung lên xuống: thanh chỉ ẩn/hiện khi bạn tự cuộn.
- Magic Capsule: tên trang dài có dấu “…” thay vì bị cắt chữ đầu; bo tròn đúng; ít tính toán mỗi khung hình khi sóng nhạc chạy; đĩa nút trên thanh đủ kích thước.

**Menu ⋮ mới và thanh một tay**
- Menu ⋮ làm lại: hàng trang web gọn một dòng, 5 nút nhanh (Tiến tới, Tải lại, Tìm, Tải xuống, Dịch), thẻ “Cho trang này” (Chặn quảng cáo, Bản máy tính, Làm tối trang, Cỡ chữ), lưới công cụ có màu theo nhóm, “Sắp xếp” để kéo đổi chỗ hoặc ẩn công cụ.
- Cài mới mặc định thanh một dòng ở dưới: Quay lại · ô địa chỉ · ô tab · ⋮, mọi nút đủ 48 dp. Chạm ô tab để xem danh sách, giữ để mở tab mới/ẩn danh; giữ nút Quay lại để xem các trang đã qua. Có chế độ tay trái.
- Nút trên thanh công cụ kiểu đĩa mờ, nút menu nổi bật.

**Video**
- “Tùy chỉnh các cử chỉ” khi xem video toàn màn hình: bật/tắt vuốt ngang để tua, vuốt dọc chỉnh âm lượng và độ sáng, nhấn giữ phát 2x. Cũng có trong Cài đặt › Video & YouTube.

**Ẩn danh**
- Khoá tab ẩn danh bằng vân tay, khuôn mặt hoặc mã khoá máy; rời Velo quá 30 giây sẽ khoá lại; ảnh xem trước trong đa nhiệm được che.

**Nhanh hơn**
- Bộ lọc quảng cáo dựng sẵn khi đóng gói: mở app nhanh hơn khoảng 6 lần ở bước nạp bộ lọc; so khớp quảng cáo nhanh hơn 5,6 lần.
- Mã được rút gọn khi đóng gói; Trợ lý, Gemini và bộ chỉnh âm chỉ nạp khi dùng tới.
- Cài đặt › “Tốc độ mở ứng dụng” cho xem thời gian mở app gần đây.
