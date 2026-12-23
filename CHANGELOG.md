# Changelog

## v1.3.6 (2026-12-23)

**Vuốt xem trang đỡ giật trên máy yếu**
- **Số trang giữ sẵn theo RAM thật của máy:** máy 3–4 GB giữ 2 trang, máy 6 GB giữ 3 trang, máy từ 8 GB giữ 4–6 trang như trước. Các tab còn lại tải lại khi bạn mở đến.
- **Tự nhận biết khi máy sắp hết RAM:** từ Android 14, hệ thống không còn báo cho ứng dụng đang mở, nên Velo tự kiểm tra sau mỗi lần tải trang hoặc đổi tab và nhường bộ nhớ lúc bạn không cuộn. Tab đang phát hoặc đang đọc to được giữ nguyên.
- **Hết khựng ở lần vuốt đầu sau khi mở trang:** khung trang không còn đổi kích thước giữa lúc cuộn. Nếu vuốt ngay khi trang vừa hiện, thanh công cụ ở yên và bắt đầu tự ẩn sau khi trang đứng yên một chút.
- **"Làm tối trang web" nhẹ hơn trên Android 10–12:** dùng cách làm tối có sẵn của WebView thay cho bộ lọc đảo màu vẽ lại ở từng khung hình. Cài đặt có ghi chú trên những máy vẫn phải dùng bộ lọc.
- **Trang nhiều video, khung nhúng:** chỉ xem phần vừa thêm vào trang, không quét lại cả trang mỗi lần.
