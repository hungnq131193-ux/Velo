# Changelog

## v1.1.1 (2026-12-12)

**Video toàn màn hình**
- Vuốt lên/xuống ở nửa trái để chỉnh độ sáng, nửa phải để chỉnh âm lượng (có thanh mức hiển thị).
- Vuốt ngang để tua, hiện ngay thời điểm sẽ tới (ví dụ `+15s  01:38 / 10:00`), áp dụng cho cả YouTube.
- Chạm 2 lần vào bên trái/phải để lùi/tới 10 giây, chạm tiếp để cộng dồn (YouTube dùng cử chỉ sẵn có của trang).
- Chạm vào video hiện nút nhanh: Khóa màn hình, Xoay, Tốc độ phát (1x → 1.25x → 1.5x → 2x → 0.5x → 0.75x).
- YouTube nét hơn: tự chọn chất lượng cao nhất tới Full HD 1080p (dữ liệu di động tối đa 720p để tiết kiệm). Chọn mức trong Cài đặt → "Chất lượng YouTube". Chất lượng bạn tự chọn trong trình phát vẫn được giữ.
- Tự chọn màn hình dọc cho video dọc (Shorts…) và ngang cho video ngang. Độ sáng trở lại như cũ khi thoát.

**Màu thanh theo trang web**
- Thanh địa chỉ, thanh công cụ và thanh trạng thái đổi màu mượt theo màu của trang (màu chủ đề trang, đầu trang hoặc nền trang); chữ và biểu tượng chuyển màu cùng lúc với nền. Trang đã từng mở hiện đúng màu ngay khi bắt đầu tải. Bật/tắt trong Cài đặt.

**Trang chủ**
- Logo Velo trên trang chủ giờ chỉ là chữ VELO dạng vector: sắc nét ở mọi màn hình, tự đổi màu theo giao diện sáng/tối.

**Nhẹ và mượt hơn**
- Bộ lọc quảng cáo được lưu sẵn dạng nhị phân: các lần mở sau nạp nhanh hơn (thử nghiệm: khoảng 5 lần) thay vì đọc lại ~104.000 quy tắc.
- Lịch sử, tab, dấu trang được giữ trong bộ nhớ và ghi gộp xuống máy, không còn đọc/ghi lại cả tệp mỗi lần mở trang.
- Toàn bộ việc nền chạy qua một bộ điều phối chung với mức ưu tiên thấp hơn giao diện, không còn tạo luồng rải rác.
- Khi Android báo thiếu RAM, Velo tự cho các tab nền ngủ, bỏ ảnh xem trước tab cũ và dọn bộ nhớ đệm.
- Tải trang nhẹ hơn: mã chặn quảng cáo (~300 KB) và mã trình phát chỉ được gửi vào trang khi trang chưa có, thay vì 3–4 lần mỗi lượt tải và mỗi lần chuyển trang nội bộ (YouTube, Facebook…).
- Trang đã tải xong 100% nhưng không báo hoàn tất thì sau 3 giây Velo tự tắt trạng thái đang tải (nút Dừng, vòng làm mới không còn bị kẹt).
- Tệp tải từ `blob:`/`data:` được giải mã và ghi ngoài luồng giao diện (hết giật khi tải ảnh/tệp lớn).

**Ổn định**
- Nếu Velo bị dừng đột ngột, lần mở sau sẽ hỏi bạn có muốn gửi báo cáo lỗi (chỉ thông tin kỹ thuật).
- Màn hình trình duyệt được tách thành các phần độc lập, dễ nâng cấp và ít ảnh hưởng lẫn nhau.
