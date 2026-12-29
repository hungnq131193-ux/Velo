# Changelog

## v1.4.0 (2026-12-29)

**Tệp tải về giữ đúng tên và đuôi**
- **Hết cảnh sai đuôi:** `.apkm`, `.xapk`, `.apks` không còn thành `.zip`; `.apk` không còn thành `.bin` khi máy chủ không khai rõ loại tệp. Các đuôi khác như `.jar`, `.cbz`, `.tgz`, `.mobileconfig`, `.7z.001` cũng được giữ nguyên.
- **Hết cảnh tên bị cụt:** `ung-dung-1.14.1-arm64.apk` không còn bị cắt thành `ung-dung-1`.
- **Tên hiện trước khi tải khớp với tên máy chủ đặt**, kể cả tên tiếng Việt có dấu.
- **Tệp không có đuôi vẫn được nhận diện:** link dạng `download.php` trả về APK, DOCX, ảnh hay PDF được lưu đúng loại; Velo không tự gắn `.bin` nữa.
- **Video, âm thanh và tệp do trang tự tạo** dùng chung cách đặt tên này. Ảnh khai sai loại vẫn được sửa về đúng định dạng thật.
