# Velo Browser

**Trình duyệt Android nhẹ, mượt, không theo dõi.** APK chỉ khoảng 2 MB, viết bằng Java thuần trên WebView của hệ thống. Không dùng thư viện ngoài, không quảng cáo, không gửi dữ liệu sử dụng.

| | |
|---|---|
| Phiên bản | 1.2.2 |
| Mã gói | `com.velo.browser` |
| Android | 7.0 trở lên (API 24), nhắm tới API 35 |
| Kích thước | ~2,1 MB |
| Ngôn ngữ giao diện | Tiếng Việt |

Tải bản mới nhất ở mục **[Releases](../../releases/latest)**. Các bản Velo đều ký cùng một khóa, nên cài đè giữ nguyên dữ liệu. Velo cũng tự báo khi có bản mới.

---

## Tính năng

### Giao diện và thao tác
- **Màu thanh theo trang web:** thanh địa chỉ, thanh công cụ và thanh trạng thái chuyển màu mượt theo trang đang xem. Chữ và biểu tượng tự đổi sáng/tối cho dễ đọc, trang đã mở trước đó hiện đúng màu ngay. Bật/tắt trong Cài đặt.
- **Ba kiểu bố cục thanh:** thanh địa chỉ ở trên + công cụ ở dưới, một thanh gộp ở trên, hoặc một thanh gộp ở dưới để dùng một tay.
- **Tự ẩn thanh khi đọc & Đảo động phát nền:** cuộn xuống là thanh co lại thành ô nhỏ ghi tên trang và số tab, viền ô sáng dần theo phần trang đã đọc; vuốt lên hoặc chạm vào ô là hiện lại. Khi video/nhạc hoặc Đọc to trang đang chạy mà chuyển sang tab khác, đảo biến thành viên phát nền có sóng âm và thời gian (`▶ 03:12`): chạm để dừng / tua / đổi tốc độ hoặc quay về tab đang phát, vuốt ngang để tắt.
- **Thanh địa chỉ Capsule:** biểu tượng trang, tên miền gọn, chấm vị trí tab, viền sáng theo tiến trình tải và nút đôi [số tab | +]. Giữ + để mở tab ẩn danh, link vừa sao chép hoặc nhân bản tab; giữ ô địa chỉ để xem lịch sử của tab.
- **Vuốt thanh để đổi tab** theo kiểu băng chuyền: trang chạy theo ngón tay, thấy trước tab bên cạnh. Vuốt lên (hoặc xuống với thanh trên) để mở dải tab và rê chọn. Hoàn tác đóng tab trong 5 giây, mở liên kết trong tab nền.
- **Ánh sáng hành động:** viền thanh địa chỉ sáng theo nhịp gõ, tia tải trang kiểu laser, mép màn hình sáng khi vuốt đổi tab, lõi sáng khi kéo làm mới, ánh sáng trên trang chủ nghiêng theo ngón tay. Chỉ chạy khi có thao tác, bật/tắt trong Cài đặt.
- **Hiệu ứng sáng tạo:** thẻ tab xòe ra như nắm bài rồi được chia từng lá và nghiêng theo ngón tay khi vuốt, tab đóng vỡ thành mảnh vụn (ẩn danh: tan như khói), kéo làm mới có "vệ tinh" đếm quảng cáo đã chặn, viền tải trang như vệt mực ngả tím khi trang nhiều quảng cáo, ô tìm kiếm co giãn từ thanh địa chỉ, trang chủ nghiêng theo máy kèm đồng hồ kim, đổi chủ đề loang màu như mực trong nước, vào ẩn danh như nhật thực, tải xong có pháo giấy và vòng năng lượng trên thông báo. Một công tắc trong Cài đặt → Giao diện, chỉ chạy khi chuyển động Đầy đủ.
- **Trang chủ "Velo Warp":** nền chiều sâu, hào quang và mưa sao băng vẽ trực tiếp, chữ VELO dạng vector. Hiệu ứng tự dừng khi tiết kiệm pin.
- **Chuyển động đồng bộ** cho mọi lớp giao diện, có ba mức Đầy đủ / Giảm / Tắt. Giao diện Sáng / Tối / Theo hệ thống.
- **Trình chuyển tab dạng lưới:** ảnh xem trước và biểu tượng trang được lưu trên máy nên không mất khi mở lại ứng dụng. Ô **Tìm tab** (từ 4 tab) lọc theo tên hoặc địa chỉ, gõ không dấu vẫn ra; giữ nút số tab → "Tìm tab" để mở thẳng. Tab đang ngủ hiện mờ kèm nhãn "Đang ngủ".
- **Cài đặt dạng ngăn kéo:** bảy nhóm rõ ràng, mỗi nhóm ghi sẵn giá trị đang dùng; kéo xuống hoặc chạm để mở, chọn ngay tại chỗ bằng nút trượt, thẻ chọn và hình minh họa vị trí thanh. Ô tìm kiếm gõ không dấu vẫn ra.
- **Gương Velo** trong Cài đặt: trình duyệt thu nhỏ biến hình theo từng thay đổi, kéo thanh trong gương để đổi vị trí thanh. Nền cực quang đổi màu theo nhóm đang mở, pháo sáng khi bật công tắc.
- **Nhớ theo từng trang** (thẻ trang trong menu): bản máy tính, tự dịch, **cỡ chữ** (70–200%) và **tối trang** được giữ riêng cho mỗi trang web.
- **Menu dạng lưới**, chạm vào phần tử để ẩn nó khỏi trang, tìm trong trang, chế độ xem trang cho máy tính.

### Trợ lý Gemini và đọc to
- **Hỏi Gemini** (menu ⋮): tóm tắt trang, hỏi đáp về nội dung trang, tóm tắt video YouTube kèm mốc thời gian bấm để tua. Khung chat luôn nằm trên bàn phím. Dùng key Gemini miễn phí của bạn (`aistudio.google.com`, key kiểu mới `AQ.…` hoặc key cũ `AIza…`), lưu mã hoá trên máy; không chạy trong ẩn danh và trên trang ngân hàng/đăng nhập.
- **Đọc to trang** (menu ⋮) hoặc trong Chế độ đọc: giọng Gemini miền Bắc (Nữ Bắc / Nam Bắc) và phát âm bản xứ tiếng các nước khi đã kết nối key; khi chọn giọng Google, chưa có key hoặc hết lượt Gemini thì đọc bằng **Google TTS tự nhiên miễn phí không giới hạn** (ưu tiên giọng mạng WaveNet/Neural2 trên máy kèm bộ đọc Google Neural 3 máy chủ dự phòng cho hơn 50 ngôn ngữ, chuẩn hoá chữ viết tắt tiếng Việt và ngắt nghỉ đúng nhịp dấu phẩy, hết câu, chuyển đoạn; tốc độ 1× bằng nhịp nói tự nhiên của người), mất mạng hoặc ẩn danh/ngân hàng thì tự chuyển giọng ngoại tuyến trên máy. Câu và từ đang đọc được tô sáng kiểu karaoke và trang tự cuộn mềm theo giọng đọc; chuyển sang tab khác vẫn đọc tiếp qua đảo động.

### Video và âm nhạc
- **Trình phát video toàn màn hình của Velo**, áp dụng cho mọi trang, kể cả YouTube và trình phát nhúng:
  - bộ điều khiển riêng: quay lại, tên video, tải video, xem nổi; lùi 10 giây / phát / tới 10 giây; thời điểm hiện tại, thanh tua (kèm dải sóng đoạn xem lại nhiều trên YouTube) và độ dài; khóa màn hình, tốc độ 0,25×–2×, vừa / lấp đầy / kéo giãn khung hình, xoay;
  - kéo thanh tua hoặc vuốt ngang để tua: hiện khung ảnh xem trước của thời điểm sẽ tới ngay phía trên viên hiển thị gọn (`+30 giây  05:23 / 20:10`), chữ số không nhảy bề rộng;
  - vuốt dọc nửa trái để chỉnh độ sáng, nửa phải để chỉnh âm lượng;
  - chạm 2 lần hai bên để lùi/tới 10 giây (cộng dồn), ở giữa để phát/tạm dừng; nhấn giữ để xem 2×; chụm hai ngón để lấp đầy màn hình;
  - có nút chuyển sang điều khiển gốc của trang khi cần (nút riêng của trang được ẩn kể cả với trình phát lạ, giữ phụ đề); video dọc tự mở màn hình dọc;
  - ra xem nổi (PiP) rồi quay lại, xoay ngang/dọc, đóng PiP rồi mở lại ứng dụng: trình phát giữ đúng toàn màn hình, không lộ thanh hệ thống; video vẫn phát trong cửa sổ nổi và trang trở về đúng chỗ đang đọc.
- **YouTube nét:** tự chọn chất lượng cao nhất tới 1080p (dùng dữ liệu di động thì tối đa 720p). Có thể chọn mức trong Cài đặt.
- **Chế độ YouTube như ứng dụng**, phát nền khi tắt màn hình, hình trong hình (PiP).
- **Thanh điều khiển nổi** cho video trên trang và trong khung nhúng: tốc độ, tải về, toàn màn hình. Nhấn giữ để xem 2×.
- **Xem tiếp:** trang chủ có hàng thẻ video đang xem dở (tên, thời gian còn lại, thanh tiến độ). Chạm để xem tiếp, YouTube mở đúng giây đã dừng; giữ để bỏ khỏi danh sách. Không ghi ở tab ẩn danh.
- **Màn hình không tự tắt** khi đang xem video có tiếng; tạm dừng hoặc chuyển tab thì tắt như bình thường.
- **Âm thanh & Chỉnh âm XDPER DSP:** bàn chỉnh âm DSP 10 dải (`20 Hz – 16 kHz`), nén âm trầm ảo đa dải (MBC `< 120 Hz`), chống vỡ tiếng Limiter `-2 dB`, 9 chế độ sẵn (`Bass mạnh`, `B&W`, `Hi-Res`, `Giọng hát`, `3D Vòm`, `Game`, `Phim`, `Ngủ ngon`, `Tùy chỉnh`), hiệu ứng vòm 3D, thích ứng âm trầm theo âm lượng và hồ sơ loa `K90PM` / `K100PM` (tự động nhả khi rời ứng dụng không phát media); kèm hẹn giờ tắt (15/30/60 phút hoặc hết bài), tốc độ phát, khuếch đại âm lượng tới 150% và chế độ chỉ nghe tiếng.

### Tải xuống
- Trình tải riêng của Velo: tệp lớn tải song song 4–8 luồng, đứt mạng thì tải tiếp từ chỗ dừng. Có thông báo tiến độ và tốc độ.
- Tải video YouTube (kể cả khi YouTube hỏi "không phải robot": dùng phiên đăng nhập YouTube trong Velo), MP4 và HLS (AES-128, fMP4, âm thanh tách riêng), HLS được ghép thành MP4. Trang có nhiều video thì chọn video cần tải.
- Tải đúng tệp do trang tự tạo (`blob:`, `data:`) với đúng tên trang đặt.

### Chặn quảng cáo và riêng tư
- **Bộ lọc khoảng 104.000 quy tắc**, tự cập nhật, chạy được với bộ lọc tiếng Việt và quy tắc tùy chỉnh.
  - Chặn yêu cầu mạng, kể cả yêu cầu qua Service Worker.
  - Ẩn khung quảng cáo trên trang.
  - Chặn mã đào coin và mã chống chặn quảng cáo.
- **Chặn cửa sổ bật lên** và **chặn trang tự nhảy** sang web hoặc ứng dụng khác.
- **Mở liên kết bằng ứng dụng:** bấm link của trang có ứng dụng trên máy (Shopee, TikTok, Facebook...) sẽ mở thẳng ứng dụng đó; menu trang có nút "Mở trong [ứng dụng]", tắt/bật trong Cài đặt.
- **DNS bảo mật (DoH)** chỉ chạy khi Velo đang mở, có nút kiểm tra đường DNS thật.
- **Tab ẩn danh** chạy trên tiến trình riêng, tách hẳn cookie và dữ liệu.
- **Kho mật khẩu mã hóa:**
  - AES-256-GCM, khóa bọc bằng mật khẩu chính (Argon2id) và Android Keystore;
  - mở bằng vân tay;
  - chỉ tự điền đúng trang đã lưu.
- **Cập nhật an toàn:** bản cập nhật trong ứng dụng được đối chiếu mã SHA-256 mà GitHub công bố cho tệp APK; tệp sai lệch bị từ chối.
- Không telemetry, không cho phép sao lưu dữ liệu ra ngoài, chỉ tin chứng chỉ của hệ thống.

### Đọc và đồng bộ
- **Đọc tiếp:** Velo nhớ bạn đã đọc tới đâu trên mỗi trang (tối đa 300 trang, 30 ngày). Mở lại trang là cuộn tới đúng chỗ đó, kèm nút "Về đầu trang". Không lưu ở tab ẩn danh.
- Chế độ đọc sạch (Giấy ấm / Đen OLED / Sáng), đọc bài thành tiếng.
- Dịch trang, lưu trang ngoại tuyến hoặc PDF.
- Đăng nhập Google để đồng bộ hai chiều lịch sử, lịch sử tìm kiếm và dấu trang qua Google Drive.
- Gợi ý tìm kiếm, sao chép hoặc chia sẻ liên kết bằng 1 chạm. Đặt Velo làm trình duyệt mặc định.

### Nhẹ và ổn định
- **Mở nhanh:** bộ lọc quảng cáo được lưu sẵn dạng chỉ mục nhị phân, các lần mở sau nạp nhanh hơn khoảng 5 lần.
- **Tải trang nhẹ:** mã chặn quảng cáo và trình phát chỉ gửi vào trang một lần cho mỗi trang. Nếu trang treo ở 100% mà không báo xong, Velo tự gỡ trạng thái đang tải.
- **Lưu dữ liệu ghi gộp:**
  - lịch sử, tab và dấu trang được giữ trong bộ nhớ;
  - chỉ ghi xuống máy theo lô, và ghi ngay khi Velo vào nền.
- **Tự giải phóng RAM:** khi Android báo thiếu bộ nhớ, tab nền được cho ngủ và bộ nhớ đệm được dọn. Tab đang xem và tab đang phát nhạc được giữ nguyên.
- **Tab tự ngủ:** tab không dùng 30 phút nhả bộ nhớ nhưng giữ lịch sử và chỗ đang đọc; mở lại là tải tiếp. Tắt được trong Cài đặt.
- **Tự dọn cache thông minh:** tối đa 12 giờ một lần, khi Velo vào nền. Bộ đệm web giữ trong hạn mức theo dung lượng trống của máy (48/128/256 MB); tệp tạm cũ được xóa; dữ liệu của trang lớn mà 45 ngày không mở được dọn, còn trang trong tab, dấu trang và lối tắt thì luôn giữ. Không dọn khi đang phát nhạc/video. Cài đặt có thước đo dung lượng và nút "Dọn ngay".
- **Đường mạng nhanh:** các trang lớn đi thẳng qua WebView, chỉ trang cần thiết mới qua lớp chuyển tiếp XHR.
- **Việc nền chạy qua một bộ điều phối chung,** ưu tiên thấp hơn giao diện.
- **Báo lỗi khi app tắt đột ngột:** lần mở sau, Velo hỏi bạn có muốn gửi báo cáo lỗi kỹ thuật không.

---

## Cài đặt và cập nhật

1. Tải tệp `Velo-<phiên bản>-vi.apk` ở [Releases](../../releases/latest).
2. Mở tệp và cho phép cài từ nguồn này nếu Android hỏi.
3. Bản mới cài đè lên bản cũ, dữ liệu được giữ nguyên.

## Tự build

Cần JDK 17 và Android SDK (platform 35, build-tools có `aapt2`, `d8`, `zipalign`, `apksigner`).

```bash
python3 -B build_velo_apk.py     # chạy toàn bộ test JVM, rồi biên dịch, đóng gói và ký
python3 -B verify_velo_apk.py    # 8 bước kiểm định APK
```

APK nằm ở `out/Velo-<VERSION>-vi.apk`.

- **Ký phát hành:** đặt các biến môi trường `VELO_KEYSTORE_BASE64`, `VELO_KEYSTORE_PASSWORD`, `VELO_KEY_ALIAS`, `VELO_KEY_PASSWORD` trước khi build.
- **Không có khóa:** APK được ký bằng khóa tạm. Bản này chỉ để thử, không cài đè được lên bản chính thức.

### Các bước kiểm định (`verify_velo_apk.py`)
1. Chữ ký APK v2/v3 hợp lệ.
2. Mã gói và phiên bản khớp với `VERSION`.
3. Dung lượng dưới 5 MB.
4. Manifest an toàn (không sao lưu, chỉ tin chứng chỉ hệ thống, không telemetry).
5. Đủ biểu tượng ở mọi mật độ màn hình.
6. `classes.dex` và bộ lọc quảng cáo hợp lệ.
7. Không có lỗi bị nuốt im lặng, không emoji, không `innerHTML` trong mã nguồn.
8. Không có khóa ký hay mật khẩu trong kho mã.

## Phát hành tự động

Workflow `.github/workflows/android.yml` chạy khi có push lên `main`, tag `v*`, pull request hoặc khi chạy tay:

- Build, chạy test và kiểm định APK.
- Đính kèm APK vào lượt chạy.
- Push lên `main` hoặc tag mới: tạo hoặc cập nhật GitHub Release `v<VERSION>`. Nội dung release lấy từ `CHANGELOG.md`.

Thêm 4 secret trong **Settings → Secrets and variables → Actions**:

| Secret | Nội dung |
|---|---|
| `VELO_KEYSTORE_BASE64` | Keystore phát hành mã hóa base64 |
| `VELO_KEYSTORE_PASSWORD` | Mật khẩu keystore |
| `VELO_KEY_ALIAS` | Alias khóa ký |
| `VELO_KEY_PASSWORD` | Mật khẩu khóa ký |

Nếu chưa có secret, CI vẫn build và kiểm định nhưng không phát hành.

**Ra bản mới:**
1. Tăng số trong `VERSION`.
2. Thay `CHANGELOG.md` bằng mục của phiên bản mới (chỉ giữ phiên bản mới nhất).
3. Push lên `main`.

## Cấu trúc mã nguồn

```
app/
  AndroidManifest.xml
  src/com/velo/browser/   mã Java (mỗi tính năng một lớp riêng)
  test/com/velo/browser/  test JVM (chạy bằng java -ea, không cần máy ảo)
  res/                          tài nguyên giao diện, biểu tượng
  assets/                       bộ lọc quảng cáo, logo chữ VELO (SVG)
docs/ARCHITECTURE.md            sơ đồ các phần và quy tắc khi thêm tính năng
scripts/                        sinh biểu tượng từ ảnh gốc trong scripts/brand
build_velo_apk.py               build + test + ký
verify_velo_apk.py              kiểm định APK
```

Màn hình trình duyệt (`VeloBrowserActivity`) chỉ điều phối. Mỗi phần có lớp riêng, ví dụ:
- `PageTintController`: màu theo trang;
- `FullscreenVideoLayer`: video toàn màn hình;
- `BarsAutoHider`: tự ẩn thanh;
- `MemoryGuard`: giải phóng RAM, tab tự ngủ;
- `VeloCacheJanitor`: tự dọn cache;
- `VeloSiteRules`: lựa chọn riêng cho từng trang;
- `ReadingPositions`, `ContinueWatching`: đọc tiếp, xem tiếp;
- `VeloExecutors`: luồng nền;
- `BrowserStorage`: lưu dữ liệu.

Xem [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) trước khi sửa hoặc thêm tính năng.

## Quy tắc đóng góp

- Không thêm thư viện ngoài. Giữ APK dưới 5 MB.
- Không tạo `new Thread(...)` hay pool riêng: dùng `VeloExecutors` (có test kiểm tra).
- Không nuốt lỗi im lặng: mọi `catch` phải ghi log hoặc xử lý.
- Phần logic thuần (tính toán, phân tích) đặt trong lớp không phụ thuộc Android, để kiểm bằng test JVM.
- Mỗi thay đổi kèm test và phải qua `build_velo_apk.py` lẫn `verify_velo_apk.py`.

## Ủng hộ

Nếu thấy Velo hữu ích, bạn có thể ủng hộ tác giả bằng nút **Ủng hộ** trên trang chủ (VietQR).

### Mã nguồn bên thứ ba
- `app/assets/ytsolver/`: bộ giải yt-dlp-ejs (Unlicense), kèm meriyah (ISC) và astring (MIT); giấy phép nằm ở đầu mỗi tệp.
