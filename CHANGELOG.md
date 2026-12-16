# Changelog

## v1.2.6 (2026-12-16)

**Tải xuống đúng định dạng tệp**
- "Tải hình ảnh xuống" (nhấn giữ ảnh) lưu đúng định dạng ảnh (.jpg, .png, .webp, .gif, .avif, .heic, .svg…) thay vì luôn ra .mp4. Ảnh giờ đi qua bộ tải tệp thường (ảnh `data:` và `blob:` cũng được), không còn qua bộ tải video.
- Mọi lượt tải đều kiểm tra định dạng thật trước khi lưu: tên tệp trong `Content-Disposition` của máy chủ (sau chuyển hướng), vài byte đầu của tệp và `Content-Type`. Ảnh từ CDN không có đuôi (`images?q=…`) không còn ra `.bin`.
- Tải video trực tiếp: liên kết thực ra là ảnh, nhạc (.mp3, .m4a, .ogg, .opus, .flac, .wav) hay .webm/.mkv/.mov được lưu với đúng đuôi và loại tệp.
- YouTube chỉ âm thanh: luồng WebM/Opus lưu thành .webm thay vì gắn nhầm .m4a.
- Tệp do trang tạo (`blob:`/`data:`) có loại chung chung (`application/octet-stream`) được nhận dạng theo nội dung, không còn tên kiểu `tep.bin.png`.
- Tệp .apk, .docx, .xlsx, .epub (bản chất là zip) và tệp văn bản (.csv, .srt…) giữ nguyên đuôi gốc.
