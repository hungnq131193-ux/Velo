# Changelog

## v1.3.5 (2026-12-22)

**Tải xuống báo đúng đến cuối**
- **Không còn dừng ở 97%:** phần trăm chạy theo dữ liệu thật đến 99%. Sau đó thông báo ghi rõ việc đang làm: "Đang ghép hình và tiếng", "Đang tạo tệp MP4", "Đang lưu vào máy", rồi mới báo "Đã tải xong".
- **Thông báo "Đã tải xong" không bị mất:** khi tải nhiều luồng cùng lúc, Android có thể bỏ qua thông báo cuối và thanh tiến trình đứng yên mãi. Kết quả nay là một thông báo riêng.
- **Thanh tiến trình cũ tự biến mất** khi mở lại Velo sau lúc bị hệ thống đóng giữa chừng. Tệp dở dang ghi rõ "Bị gián đoạn, hãy tải lại".

**Thanh công cụ**
- **Nút Trang chủ thay cho nút Quay lại.** Quay lại trang trước bằng cử chỉ hoặc phím Quay lại của máy.

**Sửa lỗi**
- Video dài chia thành nhiều đoạn ngắn không còn bị cắt cụt ở khoảng 80 phút.
- Sửa lỗi có thể làm đóng ứng dụng khi link video thực ra là một danh sách phát.
- Trang Tải xuống của tab ẩn danh hiện đúng danh sách; trước đây luôn trống.
- Không ghi được vào thư mục Download (ví dụ hết bộ nhớ) thì báo lỗi và xoá tệp dở, không báo xong với tệp hỏng.
- Tải YouTube hỏng phần tiếng thì dừng luôn phần hình, không tốn thêm dữ liệu.
- Tệp từ trang báo sai dung lượng không còn bị coi là tải lỗi.
- Tệp tạm của video ghép dở được tự dọn.
