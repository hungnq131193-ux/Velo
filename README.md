# Velo Browser

**Trình duyệt Android siêu nhẹ, mượt 60/120fps, tích hợp Trợ lý ảo cá nhân Velo AI & Phòng chỉnh âm XEQ Equalizer — không theo dõi, không thư viện ngoài.**

[![Version](https://img.shields.io/badge/phi%C3%AAn_b%E1%BA%A3n-1.4.2-2F5BEA)](../../releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B_(API_24--35)-0FAFA4)](#cài-đặt-và-cập-nhật)
[![Size](https://img.shields.io/badge/APK-~3.68_MB_Pure_Java-7B4DF5)](#kiến-trúc-mã-nguồn)
[![License: GPL v3](https://img.shields.io/badge/Gi%E1%BA%A5y_ph%C3%A9p-GPL--3.0-F59E0B)](LICENSE)

Toàn bộ ứng dụng chỉ gói gọn khoảng **3,71 MB** (đã bao gồm cả bộ lọc ~104.400 quy tắc chặn quảng cáo kèm chỉ mục nhị phân dựng sẵn `shields_index.bin` giúp bật khiên lọc tức thì ngay từ lần mở đầu tiên), được viết bằng **100% Java thuần** trên WebView hệ thống của Android — không dùng bất kỳ thư viện `.jar`/`.aar` bên ngoài nào, không quảng cáo, không thu thập dữ liệu sử dụng (Zero Telemetry).

| Thông số | Chi tiết |
|---|---|
| **Phiên bản hiện tại** | `1.4.2` (`versionCode = 10402`) |
| **Định danh gói** | `com.velo.browser` |
| **Hệ điều hành hỗ trợ** | Android 7.0 trở lên (`minSdk 24`, `targetSdk 35` — sẵn sàng cho Android 15/16 tràn viền) |
| **Dung lượng APK** | ~3,71 MB (169 module Java thuần + 5 giao diện cầu nối WebView tối ưu R8 + ~104.400 quy tắc lọc & chỉ mục nhị phân dựng sẵn) |
| **Kiểm định chất lượng** | 67 bộ kiểm thử tự động TDD trên JVM + 8 cổng kiểm định bảo mật & đóng gói |
| **Ngôn ngữ giao diện** | Tiếng Việt |
| **Giấy phép mã nguồn** | [GNU General Public License v3.0 (GPL-3.0)](LICENSE) • [Thông báo bên thứ ba](THIRD_PARTY_NOTICES.md) |

Tải bản cài đặt chính thức mới nhất tại mục **[Releases](../../releases/latest)**. Mọi bản phát hành chính thức đều ký cùng một khóa phát hành (APK Signature Scheme v2/v3), cài đè giữ nguyên toàn bộ dữ liệu và hỗ trợ cập nhật trực tiếp trong ứng dụng có đối chiếu mã băm `SHA-256`.

---

## Mục lục

1. [Điểm mới nổi bật trên bản v1.4.2](#điểm-mới-nổi-bật-trên-bản-v142)
2. [Tính năng chi tiết](#tính-năng-chi-tiết)
   - [Trợ lý Velo AI, Hỏi về trang & Đọc to Karaoke](#1-trợ-lý-velo-ai-hỏi-về-trang--đọc-to-karaoke)
   - [Giao diện, Cử chỉ & Hiệu ứng động](#2-giao-diện-cử-chỉ--hiệu-ứng-động)
   - [Trình phát Video Toàn màn hình & Phòng chỉnh âm XEQ Equalizer](#3-trình-phát-video-toàn-màn-hình--phòng-chỉnh-âm-xeq-equalizer)
   - [Trình tải Đa luồng, YouTube & HLS → MP4](#4-trình-tải-đa-luồng-youtube--hls--mp4)
   - [Khiên chặn quảng cáo, Vượt chặn nhà mạng, DNS bảo mật & Quyền riêng tư](#5-khiên-chặn-quảng-cáo-vượt-chặn-nhà-mạng-dns-bảo-mật--quyền-riêng-tư)
   - [Đọc tiếp, Dịch trang, Đồng bộ & Tương thích Web](#6-đọc-tiếp-dịch-trang-đồng-bộ--tương-thích-web)
3. [Cài đặt và cập nhật](#cài-đặt-và-cập-nhật)
4. [Hướng dẫn tự biên dịch & Kiểm định 8 cổng](#hướng-dẫn-tự-biên-dịch--kiểm-định-8-cổng)
5. [Phát hành tự động (CI/CD)](#phát-hành-tự-động-cicd)
6. [Kiến trúc mã nguồn](#kiến-trúc-mã-nguồn)
7. [Quy tắc đóng góp](#quy-tắc-đóng-góp)
8. [Giấy phép, Bản quyền & Quyền riêng tư](#giấy-phép-bản-quyền--quyền-riêng-tư)

---

## Điểm mới nổi bật trên bản v1.4.2

- **Liquid làm mới hoàn toàn:** kính trong như giọt nước, viền cong khúc xạ và bắt sáng, trên nền dải kính 3D xanh da trời; một nền sáng duy nhất cho cả chủ đề Sáng và Tối.
- **Xóa trong mục Tải xuống là xóa luôn tệp trong máy**, có hỏi lại trước khi xóa.
- **Sửa lối tắt ngay trên trang chính:** nút *Sửa* mở chế độ đổi tên, đổi địa chỉ hoặc xóa từng ô; mọi lối tắt đã thêm đều hiện ra.
- **Chuyển trang không nháy trắng** khi mở Velo, đổi tab, mở lại tab đã ngủ hay dùng chủ đề tối.
- **Lỗi chứng chỉ của máy chủ phụ không còn chặn cả trang:** Velo chỉ hỏi khi chính trang đang mở có chứng chỉ lỗi.
- **Cửa sổ nổi chỉ bật cho video bạn đang xem:** vuốt về màn hình chính không còn thu nhỏ nhầm video nền, quảng cáo không tiếng hay video đã bị trang gỡ; hình lấp đầy cửa sổ và đúng cả khi mở nhiều tab video.
- **Ẩn phần tử chọn được quảng cáo:** chạm vào quảng cáo là chọn chứ không mở link, kể cả quảng cáo trong khung nhúng, dính đáy hay có lớp phủ trong suốt.
- **Tệp tải về giữ đúng tên và đuôi:** `.apkm`, `.xapk`, `.apks` không còn thành `.zip`, `.apk` không còn thành `.bin`, tên có nhiều dấu chấm không bị cắt cụt; áp dụng cho cả tệp thường, video, âm thanh và tệp do trang tự tạo.
- **Tải video nặng hàng GB:** bỏ giới hạn 1,6 GB của video dạng luồng, ghi thẳng vào thư mục Tải xuống, tự tải tiếp khi đổi mạng hoặc mất sóng ngắn, tải tiếp khi rời Velo, có nút Hủy và báo sớm khi máy không đủ chỗ.
- **Bắt link video chính xác hơn:** Reels và video Facebook, Instagram lấy đúng video đang xem; trang có nhiều luồng thì danh sách ghi rõ dung lượng, thời lượng, độ phân giải; tải được thêm luồng DASH (.mpd).
- **Báo bản mới trên thanh thông báo**, kể cả khi Velo đang đóng: kiểm tra khoảng 12 giờ một lần, mỗi phiên bản báo đúng một lần.
- **Ẩn hẳn thanh công cụ khi xem trang** (Cài đặt → Thanh địa chỉ & cử chỉ): trang chiếm trọn màn hình; tay nắm nhỏ ở mép gọi thanh lại bằng một chạm, chạm vào trang hoặc cuộn là cất đi, kéo lên xuống để đổi chỗ.
- **Hai kiểu giao diện, *Mặc định* và *Liquid*** (Cài đặt → Giao diện): Liquid phủ kính lỏng lên toàn bộ Velo; ô địa chỉ, từng nút, công tắc và từng lựa chọn là một miếng kính riêng, bẻ cong nền ở viền và trôi theo khi cuộn (Android 13 trở lên; máy cũ hơn dùng kính mờ).
- **Thanh công cụ ở dưới không che nội dung:** ô nhập tin nhắn, thanh menu, nút mua hàng ghim ở đáy trang, trang ngắn và đoạn cuối trang dài đều nằm trọn phía trên thanh công cụ.
- **Vuốt xem trang đỡ giật trên máy yếu:** số trang giữ sẵn theo RAM thật của máy, Velo tự nhường bộ nhớ khi máy sắp hết RAM (cả trên Android 14 trở lên), khung trang không đổi kích thước giữa lúc cuộn, "Làm tối trang web" dùng cách làm tối của WebView trên Android 10–12 và trang nhiều khung nhúng không bị quét lại toàn bộ.
- **Tải xuống báo đúng đến cuối:** phần trăm chạy theo dữ liệu thật, bước ghép và lưu tệp có tên riêng, thông báo "Đã tải xong" không còn bị Android bỏ qua; video dài không bị cắt cụt, trang Tải xuống của tab ẩn danh hiện đúng danh sách.
- **Nhẹ RAM và đỡ pin hơn khi chạy nền:** trang đang ẩn nhường bộ nhớ trước để Android không phải đóng cả ứng dụng (tab đang phát hoặc đang đọc to được giữ nguyên), tab nền ngủ đúng sau 30 phút không dùng kể cả khi bạn ở yên một tab, Wi-Fi giữ chế độ tiết kiệm điện khi phát nhạc / video, và khóa giữ CPU chỉ kéo dài khi còn âm thanh thật.
- **Thay thế hoàn toàn chỉnh âm cũ bằng hệ thống Âm thanh Velo (XEQ Equalizer Engine):** loại bỏ triệt để bộ chỉnh âm cũ, chuyển toàn bộ sang kiến trúc DSP hai tầng chuẩn XEQ (`DynamicsProcessing` với 3 chế độ chuỗi xử lý *Tối đa 2x Pre+Post*, *Kiểm soát Pre→MBC*, *Trong trẻo MBC→Post*), tích hợp đầy đủ **GEQ đa độ phân giải 5 / 10 / 13 / 21 dải** nội suy logarit, **PEQ tham số 4 tầng Biquad RBJ → tổng hợp 35 dải** (`31,25 Hz – 20 kHz`), trọn bộ **26 preset XEQ gốc + Phẳng 0 dB + Tùy chỉnh**, **Bộ nén đa dải MBC 3 tầng** (*Trầm / Trung / Cao* có phân tần & hồ sơ nhanh), **Master Limiter**, **In Gain**, **Dry Mix (`0–100%`)**, **Cân bằng kênh Trái/Phải**, bộ đệm khung DSP và nhập trực tiếp preset `.xeq.json` / `.xeq.cjson` từ bộ nhớ tạm.

- **Tương thích tuyệt đối với ứng dụng Ngân hàng, VNeID & Google Play Protect:** gỡ bỏ hoàn toàn dịch vụ Trợ năng (`BIND_ACCESSIBILITY_SERVICE`) khỏi gói ứng dụng `com.velo.browser`, chấm dứt triệt để tình trạng các ứng dụng ngân hàng (LPBank Plus, Vietcombank, MB, BIDV, Techcombank, ACB...), VNeID và khóa *Cài đặt bị hạn chế* của Android 13+ chặn truy cập; Trợ lý Velo nâng cấp sang mở thẳng hội thoại bằng liên kết sâu theo số điện thoại danh bạ khớp chính xác 1-1 (`WhatsApp`, `Telegram`, `Zalo`, `Viber` kèm điền sẵn tin nhắn hoặc chép nhanh vào bộ nhớ tạm) và chia sẻ trực tiếp (`Intent.ACTION_SEND`) cho nhóm chat / Messenger.
- **Cuộn trang & kéo vuốt mượt 60/120fps:** chuyển bộ lắng nghe chạm đầu tài liệu của `VeloPlayerGuard` sang chế độ thụ động (`passive: true`) để mở khóa luồng cuộn phần cứng GPU của WebView trên mọi trang web, gộp sự kiện `pointerdown`/`touchstart` trùng lặp, bỏ gọi cầu nối JNI cuộn trùng lặp cho tài liệu chính, chặn khung mã nguồn `<pre>/<code>` nhỏ làm ẩn nhầm thanh địa chỉ, bỏ cấp phát lớp đệm FBO toàn màn hình khi mở bảng `VeloSheet`, neo lại tọa độ kéo đóng bảng, dịch tức thì tọa độ khung nhúng theo độ cuộn và vẽ ảnh xem trước thanh tua bằng `TileCropDrawable` không cấp phát `Bitmap` mới.
- **Chuẩn hoá hiển thị đa màn hình, tràn viền & độ tương phản Sáng / Tối / Ẩn danh:** thu gọn thông minh đầu trang Trình chuyển tab trên màn hình hẹp `≤ 360dp` (không cắt nút đóng `✕`), không cắt mép trên huy hiệu công cụ menu `⋮`, tự co chiều cao cuộn theo màn hình thực khi xoay ngang ở menu `⋮`, Dấu trang, Lịch sử và Trợ lý Velo (bỏ cắt viền trái quả cầu giọng nói), nâng độ tương phản chữ/biểu tượng trên nền nhấn tối (*Đọc to trang*, Đảo động nhạc nền, `VeloSheet`, *Tìm trong trang*, *Chế độ đọc ẩn danh*), căn khoảng hở động phía trên thanh điều hướng 3 nút Android 15/16 và phủ tràn viền lớp mờ trình phát video qua vùng khuyết camera.
- **Tối ưu pin sâu khi xem video, nghe nhạc & chờ nền:** tự động nhả cờ giữ sáng màn hình (`FLAG_KEEP_SCREEN_ON`) ngay khi video toàn màn hình tạm dừng hoặc phát xong, đóng băng toàn bộ tiến trình dựng trang, bộ đếm JS và vòng hỏi trạng thái `FullscreenVideoLayer` khi tắt màn hình lúc video đang tạm dừng, thay vòng lặp hỏi âm lượng mỗi 1,8 giây của `VeloAudioDsp` bằng sự kiện `VOLUME_CHANGED_ACTION` (0 lần đánh thức nền) và tự cho nghỉ sau 20 giây không chạm đối với `SettingsMirror`, quả cầu `VeloAssistantFx.Orb`, `warpWatch` của Trang tab mới cùng bộ quét DOM video trên tab ẩn.

> Xem chi tiết ghi chú phát hành của phiên bản hiện tại tại **[CHANGELOG.md](CHANGELOG.md)**.

---

## Tính năng chi tiết

### 1. Trợ lý Velo AI, Hỏi về trang & Đọc to Karaoke

- **Trợ lý kỹ thuật số mặc định của Android:** đặt Velo làm trợ lý mặc định (`VoiceInteractionService` gốc — giữ nút Nguồn/Home hoặc vuốt góc màn hình mở thẳng thẻ cực quang kèm ánh sáng viền thở theo giọng nói, tự khóa không cho gọi từ màn hình khóa để bảo vệ thiết bị).
- **Ưu tiên Gemini Helium (`gemini-helium`), dự phòng Gemini 4 Hydrogen:** dùng khóa Google AI Studio miễn phí của riêng bạn (mã hóa trong `AndroidKeyStore`), tự quét `models.list`, tự chọn mức suy nghĩ theo câu hỏi (lệnh nhanh, hỏi đáp vừa, tra cứu và phân tích cao), tự ngắt kết nối tức thì khi hủy và tự chuyển sang dòng Flash-Lite / Flash khi hạn mức bận.
- **Câu trả lời kiểm chứng được:** số nguồn đặt đúng câu, câu có số liệu không nguồn mang dấu *"chưa kiểm chứng"*, con số được đối chiếu ngay trên máy với dữ liệu vừa đọc, nút *Kiểm chứng lại* dưới mỗi câu trả lời. Giá cả, lãi suất, luật, thời tiết, tin tức không bao giờ trả lời theo trí nhớ.
- **Vị trí tùy chọn (tắt sẵn):** thời tiết và địa điểm gần đây theo vị trí gần đúng, làm tròn ~1 km, chỉ lấy khi câu hỏi cần, không lưu, không dùng ở tab ẩn danh.
- **4 chế độ cá tính & Khớp giọng Nam/Nữ tự động:** **Chuẩn mực** *(Giọng nữ thanh lịch)*, **Dễ thương** *(Giọng nữ ngọt ngào)*, **Giang hồ** *(Giọng nam trầm sắc gắt)* và **Cà khịa** *(Giọng nam hài hước)* — giữ 100% độ chính xác số liệu ở mọi chế độ; hỗ trợ **Trò chuyện giọng nói liên tục** rảnh tay (nói *"thôi"* để dừng).
- **Chống trả lời bừa & Dữ liệu trực tuyến Việt Nam:** đọc trực tiếp thông số thật của điện thoại lúc hỏi (pin, nhiệt độ, sạc, bộ nhớ, RAM, mạng, âm lượng, độ sáng); kết hợp tìm kiếm Web + đọc sâu bài báo + Wikipedia Tiếng Việt + nguồn trực tuyến (thời tiết 3 ngày Open-Meteo, giá vàng SJC/DOJI/PNJ/thế giới, giá xăng Petrolimex vùng 1 & 2, tỷ giá ngoại tệ, VNINDEX & cổ phiếu, tiền số).
- **Điều khiển điện thoại an toàn (0 dịch vụ Trợ năng — tương thích 100% app Ngân hàng):** gọi điện (chỉ đếm ngược 3 giây khi tên khớp chính xác, cuộc gọi do AI gợi ý luôn chờ bạn bấm xác nhận), soạn & gửi SMS (báo *"Đã gửi"* khi mạng xác nhận), nhắn tin Zalo / Telegram / Messenger / WhatsApp / Viber (mở thẳng khung trò chuyện qua liên kết sâu khi số điện thoại danh bạ khớp chính xác 1-1 hoặc mở bảng chia sẻ nội dung soạn sẵn), mở ứng dụng, chỉ đường, đèn pin, âm lượng, báo thức, hẹn giờ.
- **Hỏi về trang, Tóm tắt YouTube & Đọc to Karaoke** (menu `⋮`): thẻ gợi ý nhanh (*Tóm tắt*, *Số liệu chính*, *Giải thích dễ hiểu*, *Có đáng tin?*, *Dịch & tóm tắt*), mốc thời gian `[mm:ss]` trên YouTube bấm để tua thẳng tới đoạn đó; Đọc to trang kiểu Karaoke với giọng Gemini tự nhiên (`Sulafat` / `Algieba`) và **Google TTS WaveNet/Neural2 miễn phí** hơn 50 ngôn ngữ, phát nền qua Đảo động khi chuyển tab.

### 2. Giao diện, Cử chỉ & Hiệu ứng động

- **Thanh một tay phía dưới & Ba bố cục linh hoạt:** mặc định thanh một dòng ở dưới dễ thao tác một tay với các nút đĩa mờ đồng bộ màu trang (Trang chủ, Thanh địa chỉ, Số tab, nút **`+`** mở tab mới, Menu **`⋮`** dạng thẻ gọn mới); chuyển đổi tức thì giữa *Một thanh dưới*, *Một thanh trên* hoặc *Tách đôi (địa chỉ cố định ở trên + công cụ ẩn/hiện ở dưới)*, kèm **chế độ đảo chiều tay trái** cho mọi bố cục.
- **Hòa màu theo trang & Tự ẩn thanh không giật:** thanh địa chỉ, thanh công cụ và thanh trạng thái tự động bắt màu trang web với độ tương phản chữ/biểu tượng chuẩn xác; khi cuộn xuống thanh trượt gọn mượt mà không làm đổi kích thước khung trang giữa chừng, nhường chỗ cho **Đảo động (Magic Capsule)** hiển thị tiêu đề, viền sáng tiến độ đọc hoặc bộ điều khiển nhạc/video phát nền có sóng âm thời gian thực.
- **Băng chuyền đổi tab & Vuốt đóng tab nhanh:** vuốt ngang thanh công cụ để trượt trực tiếp giữa các tab 1:1 theo ngón tay; vuốt dọc mở dải thẻ xem trước rồi vuốt thẻ tab lên/xuống để đóng ngay từng tab (dải tab vẫn giữ mở để đóng tiếp, có thanh *Hoàn tác*).
- **Hiệu ứng Velo Warp tiết kiệm pin:** trang chủ cực quang nghiêng theo cảm biến kèm đồng hồ kim vector, hiệu ứng màn đêm khi mở ẩn danh và **Gương Velo** mô phỏng trực tiếp trong Cài đặt. Tự động đưa shader và cảm biến vào trạng thái nghỉ sau 20 giây không chạm (hoặc khi bật Tiết kiệm pin / giảm chuyển động) và thức dậy tức thì ngay khi chạm lại.

### 3. Trình phát Video Toàn màn hình & Phòng chỉnh âm XEQ Equalizer

- **Trình phát video toàn màn hình thống nhất cho mọi trang web:**
  - Đầy đủ khóa màn hình, tốc độ `0,25× – 2×`, tỉ lệ khung hình (*Vừa / Lấp đầy / Kéo giãn*), xoay màn hình, cửa sổ nổi chỉ khung video (**Video-Only PiP**) và nút tải nhanh;
  - Kéo thanh tua hiển thị khung hình xem trước kèm biểu đồ nhiệt đoạn xem nhiều trên YouTube;
  - **Tùy chỉnh bật/tắt riêng từng cử chỉ video:** vuốt dọc chỉnh độ sáng / âm lượng, chạm đúp tua `±10 giây` cộng dồn, nhấn giữ xem nhanh `2×` (tách khỏi nút Tạm dừng để chạm dừng ăn ngay lần đầu), chụm hai ngón phóng lấp đầy;
  - Phát nền khi tắt màn hình, tự chọn chất lượng YouTube HD (tới 1080p trên Wi-Fi, 720p trên dữ liệu di động) và hàng thẻ **Xem tiếp** trên trang chủ.
- **Âm thanh Velo (Phòng chỉnh âm XEQ Equalizer):**
  - 4 thẻ chuyên sâu chuẩn XEQ: **EQ** (chuyển đổi tức thì giữa **GEQ đồ họa `5 / 10 / 13 / 21` dải** và **PEQ tham số 4 tầng Biquad RBJ `LF / LMF / HMF / HF` → tổng hợp 35 dải `31,25 Hz – 20 kHz`**), **Bộ nén MBC** (3 tầng *Trầm / Trung / Cao* độc lập kèm 2 phân tần & 4 cấu hình MBC nhanh), **Giới hạn** (Master Limiter kiểm soát ngưỡng, hậu khuếch đại, tỷ lệ, tốc độ bắt/nhả), **Chuỗi & Kênh** (3 chế độ chuỗi *Tối đa 2x / Kiểm soát / Trong trẻo*, biên độ mở rộng `±10 dB` / `±5 dB`, *In Gain*, *Dry Mix `0–100%`*, *Cân bằng Trái/Phải*, bộ đệm khung DSP và dán trực tiếp preset `.xeq.json` / `.xeq.cjson`);
  - Trọn bộ **26 preset XEQ gốc** (*Vpower*, *V1000*, *Dre*, *Master*, *Metal*, *V500*, *Kick*, *Metal xBass*, *Turbo Clarity*, *Turbo xBass*, *Grunge*, *Pop 60*, *Pop 70*, *Pop Rock*, *Classic*, *Reggae*, *Dance*, *Fusion Pop*, *Prog Pop*, *RnB*, *Samba*, *Soul*, *V2000*, *V250*, *Volume x2*, *Volume x3*) + *Phẳng 0 dB* + *Tùy chỉnh*, tự vô hiệu hóa hiệu ứng hệ thống xung đột khi chạy và tự nhả sạch tài nguyên âm thanh ngay khi Velo tạm dừng nền.

### 4. Trình tải Đa luồng, YouTube & HLS → MP4

- **Tăng tốc đa luồng bền bỉ:** chia 4–8 luồng tải song song cho tệp lớn, tự nối lại từ đúng byte bị đứt khi chập chờn mạng.
- **Tải video & luồng trực tuyến:** hỗ trợ tải video MP4, YouTube (kể cả Shorts dọc và luồng mã hóa chữ ký động nhờ bộ giải cục bộ `ytsolver`) và luồng HLS (`#EXTM3U`, AES-128, fMP4, tách kênh âm thanh riêng) tự động ghép sạch thành tệp `.mp4` chuẩn.
- **Nhận diện đúng định dạng tệp thực tế:** giữ nguyên tên và đuôi máy chủ đặt (`.apk`, `.apkm`, `.xapk`…), chỉ dùng chữ ký byte nội dung thật và `Content-Type` khi tên thiếu đuôi hoặc để sửa đúng định dạng ảnh (`.jpg`, `.png`, `.webp`, `.gif`, `.avif`), nhạc, `.webm`/`.mkv` và âm thanh YouTube; giữ nguyên liên kết `blob:` và `data:` trước khi trang thu hồi.

### 5. Khiên chặn quảng cáo, Vượt chặn nhà mạng, DNS bảo mật & Quyền riêng tư

- **Khiên lọc ~104.400 quy tắc dựng sẵn chỉ mục nhị phân:** nạp trực tiếp từ `shields_index.bin` chỉ trong vài chục mili-giây khi khởi động lạnh; chặn quảng cáo, trình theo dõi, mã đào tiền ảo, ẩn khung trống và không chặn nhầm tài nguyên chính chủ của các trang quản trị quảng cáo/nhà xuất bản.
- **Chống bắt cú chạm & chống nhảy trang khi bấm Play:** lớp bảo vệ chạy từ đầu tài liệu (`VeloPlayerGuard`) vô hiệu hóa lớp phủ quảng cáo trong suốt đè lên trình phát và khóa mở cửa sổ / chuyển hướng chéo trang trong 10 giây sau khi bấm Play; các liên kết bị script bắt cú chạm trên trang thường được chặn lại kèm nút *Mở / Vẫn mở* và *Nhật ký chuyển trang* trong Lá chắn.
- **Tương thích kiểm tra chống bot & đăng nhập OAuth/SSO:** tự động tránh can thiệp hàm DOM trên các trang kiểm tra Cloudflare/captcha và trang đăng nhập Google, Apple, Microsoft (`VeloPageGuard`), đảm bảo quá trình xác thực và chuyển hướng trả về trang đích diễn ra trơn tru.
- **Vượt chặn nhà mạng không cần VPN & DNS bảo mật (DoH):** tự định tuyến riêng các tên miền bị chặn DNS/SNI qua proxy cục bộ kết hợp DNS-over-HTTPS và chia gói chào TLS (giữ nguyên mã hóa HTTPS đầu-cuối); ngoài ra tích hợp đường hầm DNS bảo mật cấp ứng dụng chỉ hoạt động khi Velo đang mở kèm công cụ đo tốc độ máy chủ DoH.
- **Ẩn danh cô lập tiến trình (`:incognito`) & Khóa sinh trắc học:** tách riêng hoàn toàn tiến trình, bộ nhớ, cookie và bộ đệm; phiên tab ẩn danh được mã hóa bằng khóa Android Keystore cho tới khi bạn chủ động đóng, hỗ trợ **khóa tab ẩn danh bằng vân tay / khuôn mặt** và nút chuyển nhanh *Về tab thường*.
- **Xóa dữ liệu chi tiết & Kho mật khẩu mã hóa phần cứng:** xóa dữ liệu duyệt web theo từng mục (lịch sử theo mốc thời gian, cookie & dữ liệu trang, bộ đệm, tab đang mở, quyền trang), tùy chọn *Xóa dữ liệu khi thoát*, xem và xóa sạch từng cookie của riêng một trang; kho mật khẩu bảo vệ bằng **Argon2id + Android Keystore + AES-256-GCM** chống tự điền chéo nguồn gốc.

### 6. Đọc tiếp, Dịch trang, Đồng bộ & Tương thích Web

- **Đọc tiếp & Chế độ đọc sạch:** tự nhớ vị trí cuộn của 300 bài viết gần nhất trong 30 ngày; chế độ đọc tinh gọn với 3 nền *Giấy ấm / Đen OLED / Sáng*, lưu trang ngoại tuyến và xuất PDF.
- **Dịch trang chuẩn xác:** dịch một lần chỉ áp dụng cho đúng tài liệu đang xem (tự về bản gốc khi chuyển sang trang khác); nhấn giữ nút **Dịch** để bật *Luôn dịch* cho tên miền ngoại ngữ, có kiểm tra ngôn ngữ thật của văn bản để không bật nhầm trên trang tiếng Việt.
- **Đồng bộ Google Drive hai chiều & Sao lưu dấu trang:** đồng bộ lịch sử, tìm kiếm, dấu trang và lối tắt qua tệp riêng trên Google Drive của bạn; hỗ trợ **Xuất / Nhập dấu trang** chuẩn tệp HTML.
- **Tương thích chuẩn trình duyệt hiện đại:** cửa sổ bật lên giữ nguyên liên kết với tab mở (`window.opener` / `window.close()`) cho đăng nhập và cổng thanh toán; chế độ máy tính khớp đúng phiên bản bộ máy WebView & Client Hints; quản lý quyền **Camera, Micro, Vị trí** theo từng trang, hộp đăng nhập **HTTP Basic / Digest** cho router/mạng nội bộ, và nhớ riêng cỡ chữ (`70–200%`), chế độ tối, chế độ máy tính cho từng tên miền.

---

## Cài đặt và cập nhật

1. Truy cập trang **[Releases](../../releases/latest)** và tải tệp `Velo-1.4.2-vi.apk`.
2. Mở tệp APK trên điện thoại Android (7.0 trở lên) và cấp quyền cài đặt nếu hệ thống hỏi lần đầu.
3. Các bản cập nhật mới cài đè trực tiếp lên bản cũ (hoặc cập nhật ngay trong mục *Cài đặt › Kiểm tra cập nhật* có đối chiếu `SHA-256`) mà không mất dấu trang, lịch sử, mật khẩu hay khóa kết nối Gemini.

---

## Hướng dẫn tự biên dịch & Kiểm định 8 cổng

### Yêu cầu môi trường
- **JDK 17+** (`javac`, `java`)
- **Python 3.8+**
- **Android SDK** (`platforms;android-35` và `build-tools;35.0.0` trở lên có `aapt2`, `d8.jar` / `R8`, `zipalign`, `apksigner`)
- **Node.js** (tùy chọn, phục vụ các bài kiểm thử cú pháp và mô phỏng kịch bản DOM video trong bộ test)

### Lệnh biên dịch & kiểm định

```bash
# 1. Chạy toàn bộ 67 bộ kiểm thử TDD trên JVM, dựng chỉ mục shields_index.bin, tối ưu R8, đóng gói và ký APK
python3 -B build_velo_apk.py

# 2. Chạy 8 cổng kiểm định chữ ký, bảo mật Manifest, biểu tượng, mã nguồn và dung lượng
python3 -B verify_velo_apk.py
```

Tệp đầu ra nằm tại `out/Velo-1.4.2-vi.apk`.

- **Ký khóa phát hành chính thức:** thiết lập 4 biến môi trường `VELO_KEYSTORE_BASE64`, `VELO_KEYSTORE_PASSWORD`, `VELO_KEY_ALIAS`, `VELO_KEY_PASSWORD` trước khi chạy `build_velo_apk.py`.
- **Biên dịch thử nghiệm cục bộ:** nếu không đặt biến môi trường khóa ký, trình build tự sinh khóa tạm thời để ký thử nghiệm (không dùng để cài đè lên bản phát hành chính thức).

### 8 Cổng kiểm định bắt buộc (`verify_velo_apk.py`)
1. **Gate 1 — Chữ ký APK:** xác thực chữ ký APK Signature Scheme v2/v3 hợp lệ bằng `apksigner`.
2. **Gate 2 — Đồng bộ định danh:** đối chiếu `com.velo.browser`, `versionName`, `versionCode` và `minSdkVersion = 24` khớp tuyệt đối với tệp `VERSION`.
3. **Gate 3 — Giới hạn dung lượng:** đảm bảo APK thuần nhẹ dưới ngưỡng `5.00 MB` (thực tế ~3,71 MB đã kèm chỉ mục lọc nhị phân dựng sẵn).
4. **Gate 4 — Kiểm toán AndroidManifest:** xác nhận `allowBackup=false`, cấu hình `networkSecurityConfig` chỉ tin cậy chứng chỉ hệ thống, cô lập tiến trình `:incognito` và không tồn tại quyền/thành phần theo dõi quảng cáo.
5. **Gate 5 — Chuẩn biểu tượng đa mật độ:** kiểm tra đủ biểu tượng vuông, tròn riêng biệt ở cả 5 mật độ (`mdpi` → `xxxhdpi`) cùng Adaptive Icon `anydpi-v26`.
6. **Gate 6 — Toàn vẹn Bytecode & Khiên lọc:** kiểm tra định dạng `classes.dex` chuẩn Android 7+ cùng tập quy tắc `shields_rules.txt` và các lớp bảo mật cốt lõi.
7. **Gate 7 — Vệ sinh mã nguồn tĩnh:** quét toàn bộ 178 module Java đảm bảo không có khối `catch` rỗng hay nuốt lỗi im lặng, không ký tự emoji trong mã nguồn và không gán `.innerHTML` mất an toàn CSP.
8. **Gate 8 — Chống rò rỉ bí mật:** quét toàn bộ cây thư mục và chỉ mục Git đảm bảo không chứa tệp keystore (`.jks`, `.keystore`, `.p12`) hay mật khẩu cứng.

---

## Phát hành tự động (CI/CD)

Quy trình GitHub Actions tại [`.github/workflows/android.yml`](.github/workflows/android.yml) tự động kích hoạt khi đẩy mã lên nhánh `main`, tạo thẻ `v*` hoặc mở Pull Request:
- Cài đặt Temurin JDK 17 và Android SDK Platform 35;
- Chạy trọn bộ `build_velo_apk.py` (67 bộ kiểm thử tự động TDD, dựng `shields_index.bin`, tối ưu R8) và `verify_velo_apk.py` (8 cổng kiểm định);
- Tự động tạo hoặc cập nhật **GitHub Release `v<VERSION>`** đính kèm tệp `Velo-<VERSION>-vi.apk` ký khóa phát hành cùng nội dung ghi chú từ [CHANGELOG.md](CHANGELOG.md) khi kho lưu trữ đã khai báo đủ 4 GitHub Actions Secrets (`VELO_KEYSTORE_BASE64`, `VELO_KEYSTORE_PASSWORD`, `VELO_KEY_ALIAS`, `VELO_KEY_PASSWORD`).

---

## Kiến trúc mã nguồn

```text
Velo/
├── app/
│   ├── AndroidManifest.xml              # Khai báo thành phần, tiến trình :incognito & dịch vụ trợ lý gốc
│   ├── src/com/velo/browser/            # 178 lớp Java thuần (mỗi tính năng tách thành module độc lập)
│   ├── src/org/chromium/...             # 5 giao diện cầu nối WebView tối giản (Client Hints, DocStart JS, Proxy)
│   ├── test/com/velo/browser/           # 67 bộ kiểm thử TDD chạy trực tiếp trên JVM (java -ea)
│   ├── res/                             # Tài nguyên giao diện, chủ đề sáng/tối, cấu hình VoiceInteraction
│   └── assets/                          # Bộ lọc quảng cáo, biểu tượng thương hiệu, bộ giải ytsolver
├── docs/ARCHITECTURE.md                 # Tài liệu kiến trúc chi tiết & nguyên tắc thiết kế module
├── scripts/                             # Công cụ sinh bộ biểu tượng đa mật độ & kiểm thử giao diện E2E
├── build_velo_apk.py                    # Trình điều phối kiểm thử, dựng shields_index.bin, R8, đóng gói & ký APK
├── verify_velo_apk.py                   # Bộ kiểm định bảo mật & chất lượng đóng gói 8 cổng
├── proguard-velo.pro                    # Quy tắc thu gọn & tối ưu bytecode R8 giữ toàn vẹn cầu nối JNI/JS
├── VERSION                              # Nguồn phiên bản duy nhất đồng bộ Manifest, OTA & GitHub Release
├── CHANGELOG.md                         # Nhật ký thay đổi của phiên bản hiện hành
├── LICENSE                              # Toàn văn giấy phép GNU GPL v3.0
└── THIRD_PARTY_NOTICES.md               # Thông báo bản quyền & giấy phép các thành phần bên thứ ba
```

Xem tài liệu chi tiết tại **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)** trước khi mở rộng hoặc chỉnh sửa tính năng.

---

## Quy tắc đóng góp

Mọi đóng góp thông qua Issue và Pull Request đều được hoan nghênh, tuân thủ các nguyên tắc cốt lõi của Velo:
1. **Không thêm thư viện ngoài:** viết bằng Java chuẩn trên nền tảng Android SDK gốc, giữ tổng dung lượng APK dưới `5 MB`.
2. **Quản lý luồng tập trung:** mọi tác vụ nền đi qua `VeloExecutors` (`io`, `net`, `idle`, `startLong`, `newThread`), tuyệt đối không khởi tạo `new Thread(...)` tự do (được kiểm tra tự động trong bộ test cấu trúc).
3. **Không cấp phát đối tượng trong hàm vẽ (`onDraw` / `draw`):** giữ tốc độ khung hình 60/120fps ổn định cho mọi hiệu ứng cực quang và sóng âm, đồng thời dừng vòng lặp vẽ khi khung nhìn nghỉ hoặc ẩn.
4. **Không nuốt ngoại lệ:** mọi khối `catch` phải xử lý lỗi rõ ràng hoặc ghi nhận qua `VeloLog`.
5. **Phát triển hướng kiểm thử (TDD):** tách phần xử lý logic thuần để kiểm thử trên JVM và đảm bảo vượt qua 100% `build_velo_apk.py` cùng `verify_velo_apk.py` trước khi gửi PR.

---

## Giấy phép, Bản quyền & Quyền riêng tư

### Bản quyền & Giấy phép Mã nguồn mở (`GPL-3.0`)

Copyright (C) 2026 **`hungnq131193-ux`**.

**Velo Browser** là phần mềm tự do mã nguồn mở, được phát hành theo các điều khoản của giấy phép **GNU General Public License v3.0** (hoặc bất kỳ phiên bản mới hơn nào do Free Software Foundation công bố).

- Bạn có toàn quyền sử dụng, nghiên cứu, sửa đổi và phân phối lại phần mềm theo điều kiện mọi bản phân phối lại hoặc sản phẩm phái sinh cũng phải mở mã nguồn dưới cùng giấy phép **GPL-3.0**.
- Phần mềm được cung cấp trên cơ sở **"NGUYÊN TRẠNG" (AS IS)**, không kèm theo bất kỳ bảo đảm ngầm định hay tường minh nào. Xem toàn văn pháp lý đầy đủ tại tệp **[LICENSE](LICENSE)**.
- Chi tiết bản quyền và giấy phép của các thành phần dữ liệu/cầu nối mã nguồn mở bên thứ ba (`yt-dlp-ejs` — Unlicense, `astring` — MIT, `meriyah` — ISC, giao diện cầu nối WebView — Apache-2.0, bộ lọc EasyList & cộng đồng — GPL-3.0 / CC BY-SA 3.0) được kê khai đầy đủ tại **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)**.

### Cam kết Quyền riêng tư
- **Không theo dõi:** không tích hợp SDK phân tích, không mã định danh quảng cáo, không gửi lịch sử duyệt web về bất kỳ máy chủ nào của nhà phát triển.
- **Dữ liệu AI do bạn làm chủ:** khóa Gemini API được mã hóa phần cứng trong `AndroidKeyStore` trên máy của bạn; Trợ lý Velo tự động từ chối đọc nội dung từ tab ẩn danh, cổng thanh toán, ví điện tử, ứng dụng ngân hàng và trang đăng nhập.

### Ủng hộ tác giả
Nếu Velo Browser mang lại trải nghiệm hữu ích mỗi ngày, bạn có thể mời tác giả một ly cà phê ngay qua mục **Ủng hộ** trên trang chủ của trình duyệt (hỗ trợ mã VietQR tiện lợi).
