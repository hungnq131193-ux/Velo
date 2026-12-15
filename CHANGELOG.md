# Changelog

## v1.2.2 (2026-12-15)

**Hỏi Gemini: hỗ trợ key Gemini API kiểu mới `AQ.`**
- Google AI Studio giờ chỉ tạo key dạng **`AQ.…`** (khóa ủy quyền, khoảng 53 ký tự) thay cho key `AIza…` cũ. Velo trước đây chỉ nhận key `AIza…` nên báo "không phải key Gemini". Bản này nhận cả hai dạng: dán key, tự nhận key vừa sao chép khi quay lại từ AI Studio, và kiểm tra key.
- Key vẫn được gửi qua header `x-goog-api-key` cho cả Hỏi Gemini lẫn giọng đọc Gemini. Nếu Google từ chối header với một tài khoản, Velo tự thử gửi key qua tham số `?key=` và nhớ cách nào dùng được.
- Nếu bạn dán bản rút gọn trong danh sách key của AI Studio (`AQ.Ab8RN6...`), Velo nhắc mở key và bấm **Copy key** để chép đủ cả chuỗi.
- Thông báo lỗi rõ hơn: key chưa được nhận (`401`, `ACCESS_TOKEN_TYPE_UNSUPPORTED`), key `AIza…` cũ bị Google chặn cho Gemini API (hãy tạo key `AQ.` mới).
- Key vẫn được mã hóa bằng Android Keystore và chỉ lưu trên máy.
