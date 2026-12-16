# Changelog

## v1.2.7 (2026-12-16)

**Chặn quảng cáo “bắt cú chạm” (tab mới tự mở, tự nhảy sang Shopee)**
- Script quảng cáo trên các trang phim (ví dụ hoathinh3d.si) lợi dụng bất kỳ cú chạm nào để mở cửa sổ mới hoặc chuyển trang sang Shopee/quảng cáo. Trước đây Velo coi đó là thao tác của người dùng nên cho qua dù đã bật “Chặn cửa sổ bật lên” và “Chặn tự nhảy trang”.
- Giờ khi bật hai mục này, cửa sổ mới hoặc cú chuyển sang trang khác do cú chạm tạo ra chỉ được mở khi bạn chạm đúng vào liên kết tới trang đó. Nếu bị chặn, thanh báo “Đã chặn cửa sổ tới …” / “Đã chặn chuyển sang …” hiện kèm nút “Mở” / “Vẫn mở” để mở thủ công khi cần.
- Chạm liên kết bình thường hoặc mở tab mới bằng liên kết `target=_blank`, đăng nhập Google/Facebook/Apple/Microsoft/GitHub, điều hướng trong cùng trang, gõ ô tìm kiếm và chuyển hướng của máy chủ vẫn hoạt động như cũ.
- Chạm vào liên kết của trang mà script tự mở ứng dụng (shopeevn://, intent://…) cũng bị chặn, không còn hỏi “Mở ứng dụng bên ngoài?” mỗi lần chạm.
- Chạm vào liên kết (kể cả liên kết dạng ảnh) khi đang bật chặn cửa sổ không còn mở nhầm liên kết đó trong tab mới khi thật ra trang mở một cửa sổ quảng cáo; liên kết ảnh mở đúng trang thay vì mở tệp ảnh.
- Thêm luật chặn mạng quảng cáo `xceotlsa.in` (chưa có trong các danh sách lọc công khai); luật riêng của Velo vẫn giữ sau khi danh sách lọc được cập nhật.
