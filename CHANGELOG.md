# Changelog

## v1.2.1 (2026-12-14)

**Mở liên kết bằng ứng dụng**
- Bấm vào link của một trang có ứng dụng cài trên máy (Shopee, Lazada, TikTok, Facebook, Google Maps...) sẽ mở thẳng ứng dụng đó, kể cả link đi qua trang chuyển tiếp hoặc mở tab mới; link cùng trang vẫn ở lại Velo.
- Chỉ khi chính bạn bấm: trang không thể tự đẩy bạn sang ứng dụng; không áp dụng trong tab ẩn danh; YouTube vẫn mở bằng trình phát của Velo.
- Menu trang có thêm nút **Mở trong [tên ứng dụng]** khi trang đang xem có ứng dụng; tắt/bật trong Cài đặt → **Mở liên kết bằng ứng dụng**.

**Trình phát video: sửa dứt điểm lỗi xem nổi (PiP) và xoay màn hình**
- Đóng cửa sổ nổi (PiP) bằng nút X: video và tiếng dừng hẳn ngay lập tức, không còn tự phát lại hay chạy tiếng ngầm kể cả khi đang bật phát nền.
- Mở lớn lại từ cửa sổ nổi: bấm tạm dừng (bằng nút của Velo hoặc nút của trang) hay bấm thoát toàn màn hình trong vài giây đầu đều ăn ngay, không còn bị tự phát lại hoặc kẹt toàn màn hình.
- Vừa vào cửa sổ nổi đã bấm tạm dừng hoặc đóng cửa sổ trong 3 giây đầu: lệnh phát tiếp tự động được hủy ngay; nút điều khiển trên cửa sổ nổi vẫn điều khiển được trình phát nhúng trong khung sau khi trang rời toàn màn hình.
- Phụ đề tùy biến trên các web phim (`.sub`, `.srt`, `.vtt`, lời thoại ở nửa dưới khung hình) luôn hiển thị đầy đủ dưới bộ điều khiển Velo và trong cửa sổ nổi.
- Trang tự thoát toàn màn hình lúc rời ứng dụng mà không vào PiP (mở màn đa nhiệm hoặc tắt PiP): quay lại không còn kẹt xoay ngang.

**Thanh tua có ảnh xem trước và bản đồ nhiệt**
- Kéo thanh tua hoặc vuốt ngang để tua trong trình phát Velo: hiện khung ảnh nhỏ của thời điểm sẽ tới ngay phía trên viên `+30 giây  05:23 / 20:10` (tự ẩn gọn với video bị chặn CORS hoặc trong khung khác nguồn không có bảng ảnh).
- Trên YouTube: thanh tua có thêm dải sóng mờ hiển thị những đoạn được xem lại nhiều nhất.

**Đảo động cho phát nền**
- Khi video/nhạc hoặc Đọc to trang đang chạy mà bạn chuyển sang tab khác: đảo thu gọn biến thành viên phát nền có sóng âm chuyển động theo tiếng kèm thời gian (`▶ 03:12`), đọc to trang tiếp tục đọc mượt ở tab nền.
- Chạm vào đảo để mở bảng gọn: lùi / tạm dừng / tới / đổi tốc độ hoặc chạm tên trang để quay về tab đang phát; vuốt ngang viên đảo để tắt phát nền.
- Tự ẩn khi mở video toàn màn hình, cửa sổ nổi (PiP), bàn phím hoặc lưới tab; tôn trọng chế độ Giảm / Tắt chuyển động.

**Chữ chạy theo giọng đọc (karaoke) và nhịp nghỉ Google TTS**
- Đọc to trang và Chế độ đọc: ánh xạ 1:1 TextNode DOM, mốc mệnh đề âm thanh thực (MP3/WAV PCM) và trọng số âm tiết tiếng Việt giúp khung chữ đang đọc nhảy chuẩn từng từ, tự cuộn mềm theo giọng đọc (tạm nhường khi bạn tự cuộn tay).
- Giọng Google TTS miễn phí: bù nhịp nghỉ theo tốc độ tự nhiên 1,2× để khoảng ngắt dấu phẩy, hết câu và chuyển đoạn giữ đúng nhịp người đọc.

**Chỉnh âm XDPER DSP 10 dải & trở về mã gói gốc `com.velo.browser`**
- Tích hợp trực tiếp Engine chỉnh âm XDPER DSP (`DynamicsProcessing` 10 dải Pre-EQ `20 Hz – 16 kHz` + nén âm trầm đa dải MBC `< 120 Hz` + Brickwall Limiter `-2 dB`, không cần Root): 9 chế độ âm thanh (`Bass mạnh`, `B&W`, `Hi-Res`, `Giọng hát`, `3D Vòm`, `Game`, `Phim`, `Ngủ ngon`, `Tùy chỉnh`), 5 công tắc Engine âm trầm (kèm liên động Chế độ loa sub), hiệu ứng vòm 3D (`Rộng` / `Phim` / `Gần`), 4 công tắc chi tiết không gian, bù bass thích ứng theo âm lượng và hồ sơ loa `K90PM` / `K100PM` / `Tự động`.
- Tự động nhận diện mọi nguồn âm thanh đang phát (`<video>`, `<audio>`, `new Audio()`, khung `<iframe>` nhúng và `AudioContext` WebAudio) để đưa nút **Chỉnh âm** ra ngay bên ngoài màn hình chính: viên nổi **`Chỉnh âm`** góc dưới khi có tiếng, nút `EQ` trên thanh địa chỉ Capsule, thanh đáy chế độ YouTube, thanh nổi trên video, bảng Đảo động phát nền, Trình phát toàn màn hình, Cinema Player, menu **Âm thanh & phát nhạc** và **Cài đặt**; tự nhả sạch khi rời Velo mà không phát media.
- Đưa Velo trở về mã gói gốc `com.velo.browser`.
