# Changelog

## v1.1.0 (2026-12-11)

- Sửa lỗi một số trang đọc truyện (ví dụ STV) báo "Lỗi không xác định, vui lòng thử lại sau, mã báo lỗi:4005" và không tải được nội dung chương. Nguyên nhân: WebView của Android tự gắn tên gói ứng dụng vào header `X-Requested-With` của các yêu cầu XHR, và trang từ chối yêu cầu đó. Từ bản này Velo tự gửi các yêu cầu XHR cùng nguồn đúng như trình duyệt thông thường: giữ nguyên giá trị trang đặt, hoặc không gửi header nếu trang không đặt.
- Với trang dùng chứng chỉ không khớp mà bạn đã chọn "Vẫn tiếp tục", Velo chỉ tin đúng chứng chỉ bạn đã chấp nhận cho trang đó.
