# Changelog

## v1.2.8 (2026-12-17)

**Vuốt để đóng tab**
- Vuốt từ thanh công cụ (lên từ thanh dưới, xuống từ thanh trên) để hiện dải tab như trước, rồi vuốt một thẻ tab ra khỏi hàng (lên hoặc xuống) để đóng đúng tab đó. Thẻ bay đi, các thẻ bên cạnh trượt khít lại, dải tab vẫn mở để đóng tiếp.
- Đang rê ngón chọn tab: đẩy ngón tiếp vượt qua hàng thẻ, thẻ đang chọn nhấc lên theo ngón; thả tay để đóng tab, kéo ngón về lại hàng thẻ để hủy.
- Có nút “Hoàn tác” như khi đóng tab ở nơi khác; thanh báo nằm phía trên hàng thẻ, không che thẻ. Đóng tab cuối cùng mở tab mới (ẩn danh: thoát chế độ ẩn danh).

**Mượt hơn, không phải chờ**
- Thẻ tab bay đi ngay khi thả tay; tab chỉ thật sự được đóng sau khi hoạt ảnh xong, nên cử chỉ không bị khựng.
- Dải tab được giữ sẵn (ẩn) sau lần mở đầu, lần sau vuốt lên là hiện ngay. Vuốt tiếp được ngay cả khi dải tab đang mờ dần.
- Nhạy hơn: kéo 12dp là mở dải tab (trước 18dp), vuốt thẻ 1/3 chiều cao hoặc hất nhanh là đóng; vuốt ngang đổi tab chỉ cần 1/3 quãng đường hoặc hất 450dp/s.
- Rê ngón qua lại trên hàng thẻ không còn bị dính: thẻ chỉ nhấc lên (để đóng) khi ngón tay đã vượt qua mép xa của hàng thẻ.
- Chỉ còn 1 tab vẫn vuốt lên mở được dải tab để đóng nó. Chuyển động của dải tab đều nhau ở màn 60, 90 và 120 Hz.
- Đóng tab (dải tab, danh sách tab, menu) không còn khựng: trang của tab vừa đóng ngừng ngay (không còn tiếng) nhưng được dọn khỏi bộ nhớ sau khi hoạt ảnh xong.
- Ảnh của tab đang mở trong dải tab được chụp lại ngay lúc mở dải tab; ảnh tab không bao giờ chụp nhầm lớp dải tab.

**Vượt chặn nhà mạng**
- Nguyên nhân: nhà mạng (ví dụ Viettel) chặn hai lớp. DNS trả về địa chỉ giả (127.0.0.1) cho một số trang, và thiết bị của nhà mạng còn đọc tên trang trong gói chào TLS để cắt kết nối, nên chỉ bật DNS bảo mật vẫn không vào được.
- Velo cho riêng các trang bị chặn đi qua một proxy nhỏ chạy ngay trong Velo: lấy địa chỉ thật qua DNS-over-HTTPS (ưu tiên Google), rồi chia gói chào TLS thành nhiều mảnh nhỏ, cắt ngang tên trang, để nhà mạng không đọc được. HTTPS vẫn mã hóa từ đầu đến cuối; các trang khác đi thẳng như cũ.
- Tự nhận ra trang bị chặn theo hai cách: DNS trả địa chỉ giả (kiểm tra trước khi tải, không có trang lỗi), hoặc kết nối của trang thất bại (lỗi kết nối, bị ngắt, quá thời gian, chứng chỉ sai từ máy chủ cảnh báo). Không còn hộp thoại chứng chỉ cho các trang này. Ảnh, video và dữ liệu của trang từ các tên miền CDN bị chặn cũng tự đi qua proxy.
- Hoạt động cả khi đang bật DNS bảo mật. Velo nhớ các trang bị chặn để lần sau mở ngay. Tắt/bật ở Cài đặt › Quyền riêng tư › “Vượt chặn nhà mạng”.
- Nếu WebView của máy quá cũ để dùng proxy, Velo hiện thanh “Nhà mạng đang chặn … · Mở bằng DNS bảo mật”.

**Tab ẩn danh**
- Tab ẩn danh không còn mất khi thoát app (nút Back, nút Home, vuốt Velo khỏi đa nhiệm, hệ thống đóng app). Chúng chỉ mất khi bạn đóng tab ẩn danh cuối cùng hoặc chọn “Đóng tất cả”.
- Velo chỉ giữ danh sách tab ẩn danh đang mở, trong một tệp được mã hóa AES-256 bằng khóa của Android Keystore và không đưa vào bản sao lưu. Tệp và khóa bị xóa khi phiên ẩn danh kết thúc. Lịch sử, gợi ý tìm kiếm và ảnh tab vẫn không bao giờ được ghi ở chế độ ẩn danh.
- Mọi cách mở ẩn danh (nút +, nhấn giữ nút tab, menu ⋮, danh sách tab, mở liên kết trong tab ẩn danh) đều có hiệu ứng màn đêm. Trên Android 14 trở lên, hoạt ảnh mặc định của hệ thống không còn đè lên hiệu ứng.

**Trang có kiểm tra Cloudflare**
- Nguyên nhân: trang “Just a moment…” của Cloudflare (và Turnstile, hCaptcha, reCAPTCHA, Arkose, DataDome) kiểm tra xem các hàm gốc của trình duyệt có bị thay không. Các script của Velo (khung video, giữ tệp `blob:`, chuyển tiếp X-Requested-With…) thay một số hàm đó, nên trang kiểm tra không bao giờ qua được.
- Giờ các script của Velo tự tránh khung kiểm tra và trang kiểm tra; trang thật mở ra sau khi qua kiểm tra vẫn có đủ tính năng. Chặn quảng cáo, chặn cửa sổ bật lên và chặn tự nhảy trang giữ nguyên.

**Mã nguồn**
- Gỡ khoảng 30 hàm và nhiều `import` không còn dùng; thanh “Hoàn tác” tách thành `UndoBar`.
- `docs/ARCHITECTURE.md` có thêm bản đồ “Sửa gì ở đâu” cho từng nhóm tính năng.
