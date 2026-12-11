# Velo Browser (`com.netease.cloudmusic`) — v1.0.4

Trình duyệt Android thuần nguyên bản siêu nhẹ (< 2 MB, khởi động tức thì, lướt web mượt mà, tiết kiệm pin tối đa và không chứa thư viện theo dõi bên thứ ba):

1. **Giao diện Material 3 gọn nhẹ, Thanh công cụ Cuối trang (Địa chỉ ở trên) & Sao chép liên kết 1 chạm:**
   - Tuỳ chọn giữ thanh địa chỉ ở đầu trang và đưa thanh công cụ điều hướng 5 nút (**Quay lại, Tiến tới, Trang chủ, Chuyển tab, Menu**) xuống **dưới cuối trang** để thao tác một tay dễ dàng.
   - Chạm vào thanh địa chỉ hiển thị ngay nút **Sao chép liên kết**, **Chia sẻ** và **Sửa địa chỉ** cùng gợi ý tìm kiếm thông minh, kết hợp vuốt xuống để làm mới trang.
   - Đăng nhập / đăng xuất **Tài khoản Google & Đồng bộ 2 chiều qua Google Drive** giúp đồng bộ lịch sử tìm kiếm, lịch sử duyệt web và dấu trang liền mạch khi đổi điện thoại mới.
   - Lưới thẻ chuyển tab 2 cột có ảnh xem trước trực tiếp, tự ngủ đông tab nền cũ tiết kiệm RAM/pin & **Tab Ẩn danh cô lập cookie/dữ liệu trên tiến trình riêng (`:incognito`)**.
2. **Tăng tốc tải video 4 luồng (YouTube / MP4 / HLS), Vuốt tua mọi trang web & Phát liên tục khi vuốt ra màn hình chính:**
   - Tải nhanh đa luồng 4 kết nối song song cho **YouTube** (HD 1080p, 720p, 360p, M4A), video MP4 trực tiếp và HLS (`AES-128` / `fMP4`) kèm **thông báo tiến trình `%` & tốc độ `MB/s` trên thanh thông báo Android**.
   - Vuốt ngang tua nhanh video mượt mà trên mọi trang web (HTML5, Shadow DOM, trình phát nhúng `<iframe>` và trình phát toàn màn hình); giữ video phát liên tục không bị ngắt khi vuốt cử chỉ ra màn hình chính (PiP toàn màn hình & phát nền).
3. **Chặn quảng cáo mở rộng (~104.000 quy tắc), Chặn Popup / Trang tự nhảy & DNS DoH:**
   - Tích hợp sẵn bộ lọc quảng cáo chuẩn mở rộng (danh sách chuẩn, bộ lọc tùy chỉnh, EasyList + EasyList tiếng Việt, chống chặn quảng cáo ngược & đào coin) tự cập nhật trực tiếp từ nguồn chính thức, kèm 2 công tắc chuyên dụng **Chặn cửa sổ bật lên (Popup)** và **Chặn trang tự nhảy sang web/ứng dụng khác**; chặn cả yêu cầu đi qua Service Worker của trang.
   - DNS bảo mật DoH (RFC 8484) chỉ kích hoạt khi mở ứng dụng và tự ngắt hoàn toàn khi thoát ra nền, cùng tính năng cập nhật OTA trực tiếp từ GitHub Releases.
4. **Kho mật khẩu mã hoá, mở bằng vân tay & hiệu ứng chuyển tiếp đồng bộ:**
   - Lưu và tự điền mật khẩu trên trang HTTPS; dữ liệu mã hoá AES-256-GCM trên máy, khoá bọc bằng mật khẩu chính (Argon2id) gắn email, mã khôi phục và khoá phần cứng Android Keystore (vân tay). Chỉ điền đúng trang đã lưu.
   - Mọi lớp giao diện (ô địa chỉ, menu, trình chuyển tab, hộp thoại đáy, chuyển màn hình) dùng chung một bộ thời lượng/đường cong; có tuỳ chọn Đầy đủ / Giảm / Tắt.
5. **Nghe nhạc, đọc báo & thao tác một tay (1.0.4):**
   - Hẹn giờ tắt nhạc (15/30/60 phút, hết bài), tốc độ phát, khuếch đại âm lượng 150% có giới hạn chống rè, chế độ chỉ nghe tiếng; nhấn giữ video để xem 2×.
   - Chế độ đọc sạch (Giấy ấm / Đen OLED / Sáng) kèm đọc bài thành tiếng; lưu trang PDF hoặc bản ngoại tuyến.
   - Vuốt ngang thanh công cụ để chuyển tab, hoàn tác đóng tab, mở liên kết trong tab nền, chạm để ẩn phần tử khó chịu trên trang.

## Build & Kiểm định cục bộ

```bash
python3 -B build_velo_apk.py
python3 -B verify_velo_apk.py
```

## Cấu hình Ký phát hành trên GitHub Secrets

Thêm 4 khóa bí mật vào **Settings → Secrets and variables → Actions** trên GitHub để workflow tự động ký và xuất bản GitHub Releases:
- `VELO_KEYSTORE_BASE64`: Nội dung base64 của keystore phát hành.
- `VELO_KEYSTORE_PASSWORD`: Mật khẩu mở keystore.
- `VELO_KEY_ALIAS`: Tên alias khóa ký.
- `VELO_KEY_PASSWORD`: Mật khẩu khóa ký.
