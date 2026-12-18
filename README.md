# Velo Browser

**Trình duyệt Android siêu nhẹ, mượt 60/120fps, tích hợp Trợ lý ảo cá nhân Velo AI & Phòng chỉnh âm XDPER DSP — không theo dõi, không thư viện ngoài.**

[![Version](https://img.shields.io/badge/phi%C3%AAn_b%E1%BA%A3n-1.3.1-2F5BEA)](../../releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B_(API_24--35)-0FAFA4)](#cài-đặt-và-cập-nhật)
[![Size](https://img.shields.io/badge/APK-~2.35_MB_Pure_Java-7B4DF5)](#kiến-trúc-mã-nguồn)
[![License: GPL v3](https://img.shields.io/badge/Gi%E1%BA%A5y_ph%C3%A9p-GPL--3.0-F59E0B)](LICENSE)

Toàn bộ ứng dụng chỉ gói gọn khoảng **2,35 MB**, được viết bằng **100% Java thuần** trên WebView hệ thống của Android — không dùng bất kỳ thư viện `.jar`/`.aar` bên ngoài nào, không quảng cáo, không thu thập dữ liệu sử dụng (Zero Telemetry).

| Thông số | Chi tiết |
|---|---|
| **Phiên bản hiện tại** | `1.3.1` (`versionCode = 10301`) |
| **Định danh gói** | `com.velo.browser` |
| **Hệ điều hành hỗ trợ** | Android 7.0 trở lên (`minSdk 24`, `targetSdk 35` — sẵn sàng cho Android 15/16 tràn viền) |
| **Dung lượng APK** | ~2,35 MB (144 module Java thuần + bộ lọc ~104.400 quy tắc chặn quảng cáo nén sẵn) |
| **Kiểm định chất lượng** | 54 bộ kiểm thử tự động TDD trên JVM + 8 cổng kiểm định bảo mật & đóng gói |
| **Ngôn ngữ giao diện** | Tiếng Việt |
| **Giấy phép mã nguồn** | [GNU General Public License v3.0 (GPL-3.0)](LICENSE) • [Thông báo bên thứ ba](THIRD_PARTY_NOTICES.md) |

Tải bản cài đặt chính thức mới nhất tại mục **[Releases](../../releases/latest)**. Mọi bản phát hành chính thức đều ký cùng một khóa phát hành (APK Signature Scheme v2/v3), cài đè giữ nguyên toàn bộ dữ liệu và hỗ trợ cập nhật trực tiếp trong ứng dụng có đối chiếu mã băm `SHA-256`.

---

## Mục lục

1. [Điểm mới nổi bật trên bản v1.3.1](#điểm-mới-nổi-bật-trên-bản-v131)
2. [Tính năng chi tiết](#tính-năng-chi-tiết)
   - [Trợ lý Velo AI, Hỏi về trang & Đọc to Karaoke](#1-trợ-lý-velo-ai-hỏi-về-trang--đọc-to-karaoke)
   - [Giao diện, Cử chỉ & Hiệu ứng động](#2-giao-diện-cử-chỉ--hiệu-ứng-động)
   - [Trình phát Video Toàn màn hình & Phòng chỉnh âm XDPER DSP](#3-trình-phát-video-toàn-màn-hình--phòng-chỉnh-âm-xdper-dsp)
   - [Trình tải Đa luồng, YouTube & HLS → MP4](#4-trình-tải-đa-luồng-youtube--hls--mp4)
   - [Khiên chặn quảng cáo, DNS bảo mật & Quyền riêng tư](#5-khiên-chặn-quảng-cáo-dns-bảo-mật--quyền-riêng-tư)
   - [Đọc tiếp, Đồng bộ & Tối ưu bộ nhớ](#6-đọc-tiếp-đồng-bộ--tối-ưu-bộ-nhớ)
3. [Cài đặt và cập nhật](#cài-đặt-và-cập-nhật)
4. [Hướng dẫn tự biên dịch & Kiểm định 8 cổng](#hướng-dẫn-tự-biên-dịch--kiểm-định-8-cổng)
5. [Phát hành tự động (CI/CD)](#phát-hành-tự-động-cicd)
6. [Kiến trúc mã nguồn](#kiến-trúc-mã-nguồn)
7. [Quy tắc đóng góp](#quy-tắc-đóng-góp)
8. [Giấy phép, Bản quyền & Quyền riêng tư](#giấy-phép-bản-quyền--quyền-riêng-tư)

---

## Điểm mới nổi bật trên bản v1.3.1

- **Đăng nhập Google mượt trên AdMob và các trang quản trị tương tự:** sửa lỗi quy tắc chặn quảng cáo chặn nhầm liên kết mở tab đăng nhập hoặc tài nguyên chính chủ trên các bảng điều khiển nhà xuất bản (`admob.google.com` / `apps.admob.com`, Zalo Ads, Lazada/Tiki Ads...); giữ nguyên hàm DOM gốc trên trang đăng nhập Google/Apple/Microsoft và không chặn bước chuyển hướng trả về trang đích sau khi đăng nhập / xác minh 2 bước.
- **Nút `+` mở tab mới trở lại trên thanh một dòng:** đặt cạnh ô số tab với kiểu đĩa mờ đồng bộ màu trang — chạm 1 lần mở tab mới ngay, nhấn giữ hoặc nhấn‑rê‑thả mở menu nhanh (Tab mới, Tab ẩn danh, Mở liên kết đã chép), hỗ trợ cả chế độ tay trái.
- **Không còn tự bật chế độ dịch khi mở trang:** dọn sạch danh sách tự dịch lưu nhầm từ các bản cũ, giới hạn dịch một lần trong phạm vi trang đang xem (sang trang khác, tải lại hoặc về Trang chủ tự về bản gốc), và kiểm tra ngôn ngữ thật của nội dung để không bật thanh dịch trên trang tiếng Việt.
- **Tải trang nhanh hơn, hết nghẽn luồng mạng:** tách riêng luồng phân giải DNS của bộ vượt chặn nhà mạng và gộp yêu cầu trùng tên miền CDN; giảm đọc header JNI và kiểm tra cookie trên luồng giao diện.
- **Giảm tải pin nhưng giữ nguyên độ mượt & chất lượng:** bỏ quét DOM định kỳ trên trang chữ, chỉ bật bộ đếm tiến độ media khi đang phát, nhả ngay bộ xử lý âm thanh DSP khi nhạc nền tạm dừng, và tự cho nghỉ cảm biến nghiêng / hiệu ứng nền sau 20 giây không chạm (thức dậy tức thì khi chạm lại).

### Từ bản v1.3.0

- **Xoá dữ liệu duyệt web chuẩn chỉnh:** chọn từng mục (lịch sử, cookie và dữ liệu trang, bộ nhớ đệm, tab, quyền trang) có số lượng/dung lượng, khoảng thời gian cho lịch sử, “Xoá dữ liệu khi thoát”, xoá sạch cookie của một trang (cả cookie bảo mật và cookie tên miền chính) và xem từng cookie.
- **Thanh công cụ và Magic Capsule mượt hơn:** quay lại app không còn khựng, không còn dải thanh trống, tên trang không bị chèn ép, chế độ tay trái cho mọi bố cục, trang đã dịch không làm thanh rung.
- **Menu ⋮ mới, thanh một tay ở dưới** (mặc định khi cài mới), nút đĩa mờ.
- **Tùy chỉnh cử chỉ khi xem video**, **khoá tab ẩn danh bằng vân tay/khuôn mặt**, mở app và chặn quảng cáo nhanh hơn.

### Từ bản v1.2.9

- **Nút “+” mở tab mới ngay:** không còn tự bật ô nhập địa chỉ và bàn phím.
- **Từ ẩn danh về tab thường dễ dàng:** nút “Về tab thường” trên trang ẩn danh, trong menu nhấn giữ nút “+”/nút tab và menu ⋮; nút Back ở trang đầu cũng về tab thường. Tab ẩn danh vẫn được giữ đến khi bạn đóng chúng.
- **Bấm play video không bị nhảy trang:** lớp chặn chạy trước mọi script của trang; 10 giây sau khi chạm trình phát, trang không mở được tab/cửa sổ nào (kể cả “tab-under” cùng trang), không chuyển tab gốc sang trang khác, không gửi form ra ngoài; script quảng cáo không nuốt được cú chạm play. Có “Nhật ký chuyển trang” trong Lá chắn để gửi khi trang vẫn nhảy.

### Từ bản v1.2.8

- **Vuốt để đóng tab:** vuốt từ thanh công cụ để hiện dải tab, rồi vuốt thẻ tab lên (hoặc xuống, với thanh ở trên) để đóng đúng tab đó; đang rê ngón chọn tab thì đẩy tiếp qua hàng thẻ và thả tay cũng đóng tab. Dải tab vẫn mở để đóng tiếp, có nút “Hoàn tác”.
- **Vượt chặn nhà mạng:** nhà mạng vừa trả địa chỉ giả qua DNS vừa đọc tên trang trong gói chào TLS; Velo cho riêng các trang bị chặn đi qua proxy nội bộ, dùng địa chỉ thật từ DNS-over-HTTPS và chia gói chào TLS cắt ngang tên trang. Không cần VPN, HTTPS vẫn mã hóa đầu-cuối.
- **Tab ẩn danh không mất khi thoát app:** danh sách tab được mã hóa bằng khóa Android Keystore, chỉ xóa khi bạn đóng tab ẩn danh; mọi cách mở ẩn danh đều có hiệu ứng màn đêm.
- **Trang có kiểm tra Cloudflare:** script của Velo tự tránh trang “Just a moment…”/captcha; chặn quảng cáo và chặn nhảy trang vẫn giữ nguyên.
- **Mượt, không phải chờ:** thẻ tab bay đi ngay, tab đóng sau hoạt ảnh; dải tab hiện ngay khi vuốt; ngưỡng vuốt nhạy hơn.

### Từ bản v1.2.7

- **Chặn quảng cáo “bắt cú chạm”:** trên các trang phim (như hoathinh3d.si), chạm vào trang không còn bị script quảng cáo lợi dụng để mở tab mới, nhảy sang Shopee hay tự mở ứng dụng. Khi bật “Chặn cửa sổ bật lên” / “Chặn tự nhảy trang”, cú chạm chỉ được mở đúng trang web của liên kết bạn chạm; trường hợp bị chặn hiện thanh báo kèm nút “Mở” / “Vẫn mở”.

### Từ bản v1.2.6

- **Tải xuống đúng định dạng:** ảnh lưu đúng .jpg/.png/.webp/.gif/.avif (không còn ra .mp4); mọi tệp được nhận dạng theo tên máy chủ gửi, nội dung thật và `Content-Type` trước khi lưu; nhạc, .webm/.mkv và âm thanh YouTube cũng mang đúng đuôi.

### Từ bản v1.2.5

- **Ẩn/hiện thanh khi cuộn mượt, không giật:** trang không còn bị đổi kích thước giữa lúc cuộn; thanh chỉ trượt đi và Magic Capsule hiện lên cùng lúc.
- **Bố cục tách đôi:** thanh địa chỉ ở trên đứng yên, chỉ thanh công cụ dưới ẩn khi cuộn.

### Từ bản v1.2.4

- **Đăng nhập bằng cửa sổ bật lên hoạt động:** cửa sổ do trang mở là một tab thật, trang gốc vẫn nhận kết quả đăng nhập / thanh toán; `window.close()` đóng tab và quay về trang gốc.
- **Camera, micro, vị trí theo từng trang** (họp video, quét QR, eKYC, bản đồ) và **hộp đăng nhập HTTP** cho router / trang nội bộ.
- **Chế độ máy tính khai đúng phiên bản bộ máy**, XHR có sẵn `X-Requested-With` đi thẳng qua WebView nên nhanh hơn.
- **Trợ lý an toàn hơn:** chỉ tự gọi khi tên khớp đúng (cuộc gọi do Gemini đề xuất luôn chờ bạn xác nhận), SMS báo "Đã gửi" khi máy xác nhận, "Velo tự bấm gửi" chỉ gửi khi tên khớp hoàn toàn, không gọi trợ lý từ màn hình khóa.
- **Xuất / Nhập dấu trang** bằng tệp HTML chuẩn của các trình duyệt.

### Từ bản v1.2.3

- **Trợ lý ảo cá nhân Velo AI toàn diện (gọi đè lên mọi ứng dụng):** đặt Velo làm *Trợ lý kỹ thuật số mặc định* của Android (`VoiceInteractionService` gốc — giữ nút Nguồn/Home hoặc vuốt góc màn hình mở thẳng thẻ cực quang kèm ánh sáng viền màn hình thở theo giọng nói, **bỏ hẳn vòng sáng trắng tròn của hệ thống**).
- **Ưu tiên Gemini 4 Hydrogen (`gemini-4-hydrogen`) phản hồi tức thì:** tự động quét đa trang `models.list`, kích hoạt suy luận tốc độ cao `thinkingLevel: low` cho dòng Gemini 4, chạy trên luồng mạng độc lập, tự ngắt socket tức thì khi hủy và tự động chuyển dự phòng sang dòng Flash-Lite/Flash khi hạn mức miễn phí bận.
- **4 chế độ cá tính đặc sắc & Tự động khớp giọng Nam/Nữ:** **Chuẩn mực** *(Giọng nữ thanh lịch)*, **Dễ thương** *(Giọng nữ em gái ngọt ngào)*, **Giang hồ** *(Giọng nam trầm bụi đời, đối đáp sắc gắt)* và **Cà khịa** *(Giọng nam lầy lội hài hước)* — giữ 100% độ chính xác của số liệu và thao tác điều khiển máy ở mọi chế độ.
- **Chống trả lời bừa & Tìm kiếm Web đa nguồn + Dữ liệu trực tuyến Việt Nam:** đọc trực tiếp thông số thật của điện thoại lúc hỏi (pin, nhiệt độ, sạc, bộ nhớ, RAM, mạng, âm lượng, độ sáng); tra cứu kết hợp DuckDuckGo Việt Nam + đọc sâu toàn văn bài viết + Wikipedia Tiếng Việt + nguồn trực tuyến (thời tiết 3 ngày Open-Meteo, giá vàng SJC/DOJI/PNJ/thế giới, giá xăng Petrolimex vùng 1 & 2, tỷ giá ngoại tệ, VNINDEX & cổ phiếu Việt Nam, Bitcoin/tiền số).
- **Làm việc trên điện thoại thay bạn:** gọi điện (đếm ngược 3 giây có nút Hủy khi tên khớp đúng, còn lại chờ bạn xác nhận), soạn & gửi SMS, nhắn tin qua Zalo / Telegram / Messenger / WhatsApp / Viber (hỗ trợ dịch vụ Trợ năng tự tìm người/nhóm và bấm Gửi), mở đúng ứng dụng cài trên máy, chỉ đường, bật/tắt đèn pin, chỉnh âm lượng, báo thức, hẹn giờ.
- **Phòng chỉnh âm Âm thanh Velo (XDPER DSP) giao diện mới & Dừng video 1 chạm:** bộ cân bằng cực quang kéo trực tiếp điểm sáng trên đường cong 10 dải kèm đường đáp tuyến thực tế sau Engine; khắc phục triệt để kẹt cờ PiP giúp dừng/phát video nhạy ngay lần chạm đầu tiên.

---

## Tính năng chi tiết

### 1. Trợ lý Velo AI, Hỏi về trang & Đọc to Karaoke

- **Trò chuyện giọng nói tự nhiên & rảnh tay:** chạm quả cầu cực quang bên trái khung nhập để nói (chữ hiện trực tiếp theo lời nói), Velo trả lời và tự đọc thành tiếng theo đúng giọng Nam/Nữ cùng cao độ của nhân cách đang chọn. Bật **Trò chuyện liên tục** để hội thoại nhiều lượt không cần chạm lại; nói *"thôi"* để dừng.
- **4 cá tính nhân vật rõ nét:** chuyển ngay bằng nút **`Chế độ: ...`** dưới khung chat, trong *Cài đặt › Phong cách trả lời*, hoặc ra lệnh bằng giọng nói (*"đổi sang chế độ dễ thương"*, *"bật chế độ giang hồ"*, *"chế độ cà khịa"*, *"về chế độ chuẩn mực"*).
- **Đọc báo & đọc trang thay bạn:** nói *"tổng hợp tin tức hôm nay"*, *"tin thể thao mới nhất"*, *"VnExpress có gì mới"* hoặc gửi một đường dẫn / nói *"trang này"* để Velo đọc nhiều nguồn báo lớn, gộp tin trùng và tóm tắt kèm thẻ nguồn `[1] [2]` bấm mở ngay.
- **Hỏi về trang & Tóm tắt Video YouTube** (menu `⋮`): dùng chung giao diện chat cực quang với Trợ lý Velo, có sẵn thẻ gợi ý nhanh (*Tóm tắt*, *Số liệu chính*, *Giải thích dễ hiểu*, *Có đáng tin?*, *Dịch & tóm tắt*), mốc thời gian `[mm:ss]` trên YouTube bấm để tua thẳng tới đúng đoạn. Tự động vô hiệu hóa ở tab ẩn danh và các trang ngân hàng, ví điện tử, đăng nhập để bảo vệ dữ liệu nhạy cảm.
- **Đọc to trang kiểu Karaoke** (menu `⋮` hoặc trong Chế độ đọc): hỗ trợ giọng Gemini tự nhiên (`Sulafat` / `Algieba`) khi có key và **Google TTS WaveNet/Neural2 miễn phí không giới hạn** cho hơn 50 ngôn ngữ (chuẩn hóa từ viết tắt tiếng Việt, ngắt nghỉ đúng nhịp dấu câu, tốc độ 1× tự nhiên), tự lùi về giọng ngoại tuyến khi mất mạng; tô sáng từng câu/từ đang đọc và phát nền qua Đảo động khi chuyển tab.

### 2. Giao diện, Cử chỉ & Hiệu ứng động

- **Màu thanh theo trang web:** thanh địa chỉ, thanh công cụ và thanh trạng thái tự động hòa màu mượt theo trang đang xem, tự cân chỉnh độ tương phản chữ/biểu tượng sáng – tối.
- **Ba bố cục linh hoạt:** thanh địa chỉ trên + công cụ dưới, một thanh gộp phía trên, hoặc một thanh gộp phía dưới tối ưu thao tác một tay.
- **Tự ẩn thanh & Đảo động phát nền:** cuộn xuống thu gọn thành viên đảo hiển thị tiêu đề kèm viền sáng tiến độ đọc; khi chuyển khỏi tab đang phát video/nhạc hoặc Đọc to, viên đảo biến thành trình điều khiển phát nền có sóng âm và thời gian thực.
- **Thanh địa chỉ Capsule & Băng chuyền đổi tab:** vuốt ngang thanh địa chỉ để trượt trực tiếp giữa các tab 1:1 theo ngón tay; vuốt dọc mở dải thẻ xem trước để rê chọn nhanh; hoàn tác đóng tab trong 5 giây.
- **Ánh sáng hành động & Hiệu ứng sáng tạo:** viền sáng theo nhịp gõ, tia tải trang laser, thẻ tab xòe chia bài và nghiêng 3D theo ngón tay, mảnh vỡ khi đóng tab (tab ẩn danh tan thành khói), nhật thực khi vào ẩn danh, trang chủ **Velo Warp** nghiêng theo cảm biến con quay kèm đồng hồ kim vector. Tự tắt khi máy bật Tiết kiệm pin hoặc người dùng chọn mức chuyển động *Giảm / Tắt*.
- **Cài đặt ngăn kéo & Gương Velo:** 7 ngăn cài đặt kéo mở trực quan có tìm kiếm tiếng Việt không dấu và mô hình trình duyệt thu nhỏ biến đổi trực tiếp khi kéo đổi vị trí thanh; nhớ riêng chế độ máy tính, tự dịch, cỡ chữ (70–200%) và giao diện tối cho từng tên miền.

### 3. Trình phát Video Toàn màn hình & Phòng chỉnh âm XDPER DSP

- **Trình phát video toàn màn hình riêng cho mọi trang web:**
  - Bộ điều khiển đồng nhất: khóa màn hình, tốc độ `0,25× – 2×`, tỉ lệ khung hình (*Vừa / Lấp đầy / Kéo giãn*), xoay màn hình, xem nổi (PiP), tải video nhanh;
  - Kéo thanh tua hoặc vuốt ngang hiển thị khung hình xem trước kèm biểu đồ nhiệt đoạn xem nhiều trên YouTube;
  - Vuốt dọc nửa trái chỉnh độ sáng, nửa phải chỉnh âm lượng; chạm đúp hai bên tua `±10 giây` cộng dồn; nhấn giữ xem nhanh `2×` (tách biệt thông minh khỏi nút Tạm dừng để bấm dừng ăn ngay từ lần chạm đầu); chụm hai ngón phóng lấp đầy;
  - Hỗ trợ phát nền khi tắt màn hình, tự chọn độ phân giải YouTube cao nhất (tới 1080p trên Wi-Fi, 720p trên dữ liệu di động) và hàng thẻ **Xem tiếp** ngay trên trang chủ.
- **Âm thanh Velo (Phòng chỉnh âm XDPER DSP):**
  - 4 thẻ trượt chuyên sâu: **Cân bằng** (kéo trực tiếp điểm sáng trên đường cong EQ 10 dải `20 Hz – 16 kHz`, hiển thị dB thời gian thực và đường nét đứt âm thanh thực tế sau Engine), **Âm trầm** (nén âm trầm ảo đa dải MBC `< 120 Hz`, tốc độ xung kích), **Không gian** (âm thanh vòm 3D *Rộng / Phim / Gần*), **Tinh chỉnh** (hồ sơ loa `K90PM` / `K100PM`, Pre-gain, Limiter chống vỡ tiếng `-2 dB`);
  - 9 cấu hình sẵn (*Bass mạnh*, *B&W*, *Hi-Res*, *Giọng hát*, *3D Vòm*, *Game*, *Phim*, *Ngủ ngon*, *Tùy chỉnh*), khuếch đại âm lượng tới 150%, hẹn giờ tắt và chế độ chỉ nghe âm thanh.

### 4. Trình tải Đa luồng, YouTube & HLS → MP4

- **Tăng tốc đa luồng:** tự chia 4–8 luồng tải song song cho tệp dung lượng lớn, tự động nối lại từ đúng byte bị đứt khi rớt mạng.
- **Tải video thông minh:** hỗ trợ tải video MP4, YouTube (kể cả Shorts dọc và luồng có mã hóa chữ ký động nhờ bộ giải cục bộ `ytsolver`) và luồng phát trực tuyến HLS (`#EXTM3U`, AES-128, fMP4, tách kênh âm thanh riêng) tự động ghép sạch thành tệp `.mp4` chuẩn. Hỗ trợ đầy đủ liên kết `blob:` và `data:` đúng tên tệp gốc.

### 5. Khiên chặn quảng cáo, DNS bảo mật & Quyền riêng tư

- **Khiên lọc ~104.400 quy tắc tốc độ cao:** biên dịch sẵn sang chỉ mục nhị phân (`shields_index.bin`) giúp khởi động nhanh gấp ~5 lần; chặn yêu cầu quảng cáo/theo dõi (kể cả từ Service Worker), ẩn khung trống, chặn mã đào tiền ảo, chống cửa sổ bật lên và chặn tự động chuyển hướng rác.
- **DNS bảo mật (DoH nội bộ):** đường hầm DNS-over-HTTPS cấp ứng dụng có ghép kênh TLS chỉ hoạt động khi Velo đang mở (không chạy ngầm hao pin), kèm công cụ đo kiểm đường truyền DNS thực tế.
- **Ẩn danh cô lập tiến trình (`:incognito`):** tách biệt hoàn toàn tiến trình, bộ nhớ, cookie và bộ đệm khỏi chế độ duyệt thường.
- **Kho mật khẩu mã hóa chuẩn quân sự:** dẫn xuất khóa bằng **Argon2id** kết hợp khóa phần cứng **Android Keystore** và mã hóa **AES-256-GCM**, mở khóa sinh trắc học vân tay, chống tự điền chéo tên miền.

### 6. Đọc tiếp, Đồng bộ & Tối ưu bộ nhớ

- **Đọc tiếp & Chế độ đọc sạch:** tự nhớ vị trí cuộn của 300 bài viết gần nhất trong 30 ngày; chế độ đọc tinh gọn với 3 nền *Giấy ấm / Đen OLED / Sáng*, hỗ trợ dịch trang, lưu trang ngoại tuyến và xuất PDF.
- **Đồng bộ Google Drive hai chiều:** đồng bộ an toàn dấu trang, lịch sử duyệt và lịch sử tìm kiếm qua không gian lưu trữ riêng trên Google Drive của người dùng.
- **Quản trị RAM & Tự dọn bộ đệm:** tự cho tab nền không dùng sau 30 phút vào trạng thái ngủ (giữ nguyên lịch sử và vị trí đọc, bảo toàn tab đang phát nhạc), ghi gộp dữ liệu theo lô giảm hao mòn bộ nhớ flash, và tự dọn bộ đệm thông minh theo dung lượng trống của máy (`VeloCacheJanitor`).

---

## Cài đặt và cập nhật

1. Truy cập trang **[Releases](../../releases/latest)** và tải tệp `Velo-1.3.1-vi.apk`.
2. Mở tệp APK trên điện thoại Android (7.0 trở lên) và cấp quyền cài đặt nếu hệ thống hỏi lần đầu.
3. Các bản cập nhật mới cài đè trực tiếp lên bản cũ mà không mất dấu trang, lịch sử, mật khẩu hay khóa kết nối Gemini.

---

## Hướng dẫn tự biên dịch & Kiểm định 8 cổng

### Yêu cầu môi trường
- **JDK 17+** (`javac`, `java`)
- **Python 3.8+**
- **Android SDK** (`platforms;android-35` và `build-tools;35.0.0` trở lên có `aapt2`, `d8`, `zipalign`, `apksigner`)
- **Node.js** (tùy chọn, phục vụ các bài kiểm thử cú pháp và mô phỏng kịch bản DOM video trong bộ test)

### Lệnh biên dịch & kiểm định

```bash
# 1. Chạy toàn bộ 54 bộ kiểm thử TDD trên JVM, biên dịch DEX, đóng gói, căn chỉnh và ký APK
python3 -B build_velo_apk.py

# 2. Chạy 8 cổng kiểm định chữ ký, bảo mật Manifest, biểu tượng, mã nguồn và dung lượng
python3 -B verify_velo_apk.py
```

Tệp đầu ra nằm tại `out/Velo-1.3.1-vi.apk`.

- **Ký khóa phát hành chính thức:** thiết lập 4 biến môi trường `VELO_KEYSTORE_BASE64`, `VELO_KEYSTORE_PASSWORD`, `VELO_KEY_ALIAS`, `VELO_KEY_PASSWORD` trước khi chạy `build_velo_apk.py`.
- **Biên dịch thử nghiệm cục bộ:** nếu không đặt biến môi trường khóa ký, trình build tự sinh khóa tạm thời để ký thử nghiệm (không dùng để cài đè lên bản phát hành chính thức).

### 8 Cổng kiểm định bắt buộc (`verify_velo_apk.py`)
1. **Gate 1 — Chữ ký APK:** xác thực chữ ký APK Signature Scheme v2/v3 hợp lệ bằng `apksigner`.
2. **Gate 2 — Đồng bộ định danh:** đối chiếu `com.velo.browser`, `versionName`, `versionCode` và `minSdkVersion = 24` khớp tuyệt đối với tệp `VERSION`.
3. **Gate 3 — Giới hạn dung lượng:** đảm bảo APK thuần nhẹ dưới ngưỡng `5.00 MB` (thực tế ~2,35 MB).
4. **Gate 4 — Kiểm toán AndroidManifest:** xác nhận `allowBackup=false`, cấu hình `networkSecurityConfig` chỉ tin cậy chứng chỉ hệ thống, cô lập tiến trình `:incognito` và không tồn tại quyền/thành phần theo dõi quảng cáo.
5. **Gate 5 — Chuẩn biểu tượng đa mật độ:** kiểm tra đủ biểu tượng vuông, tròn riêng biệt ở cả 5 mật độ (`mdpi` → `xxxhdpi`) cùng Adaptive Icon `anydpi-v26`.
6. **Gate 6 — Toàn vẹn Bytecode & Khiên lọc:** kiểm tra định dạng `classes.dex` chuẩn Android 7+ cùng tập quy tắc `shields_rules.txt`.
7. **Gate 7 — Vệ sinh mã nguồn tĩnh:** quét toàn bộ 140 module Java đảm bảo không có khối `catch` rỗng hay nuốt lỗi im lặng, không ký tự emoji trong mã nguồn và không gán `.innerHTML` mất an toàn CSP.
8. **Gate 8 — Chống rò rỉ bí mật:** quét toàn bộ cây thư mục và chỉ mục Git đảm bảo không chứa tệp keystore (`.jks`, `.keystore`, `.p12`) hay mật khẩu cứng.

---

## Phát hành tự động (CI/CD)

Quy trình GitHub Actions tại [`.github/workflows/android.yml`](.github/workflows/android.yml) tự động kích hoạt khi đẩy mã lên nhánh `main`, tạo thẻ `v*` hoặc mở Pull Request:
- Cài đặt Temurin JDK 17 và Android SDK Platform 35;
- Chạy trọn bộ `build_velo_apk.py` (37 bộ unit test) và `verify_velo_apk.py` (8 cổng kiểm định);
- Tự động tạo hoặc cập nhật **GitHub Release `v<VERSION>`** đính kèm tệp `Velo-<VERSION>-vi.apk` ký khóa phát hành cùng nội dung ghi chú từ [CHANGELOG.md](CHANGELOG.md) khi kho lưu trữ đã khai báo đủ 4 GitHub Actions Secrets (`VELO_KEYSTORE_BASE64`, `VELO_KEYSTORE_PASSWORD`, `VELO_KEY_ALIAS`, `VELO_KEY_PASSWORD`).

---

## Kiến trúc mã nguồn

```text
Velo/
├── app/
│   ├── AndroidManifest.xml              # Khai báo thành phần, tiến trình :incognito & dịch vụ trợ lý gốc
│   ├── src/com/velo/browser/            # 128 lớp Java thuần (mỗi tính năng tách thành module độc lập)
│   ├── src/org/chromium/...             # 4 giao diện cầu nối WebView tối giản
│   ├── test/com/velo/browser/           # 43 bộ kiểm thử TDD chạy trực tiếp trên JVM (java -ea)
│   ├── res/                             # Tài nguyên giao diện, chủ đề sáng/tối, cấu hình VoiceInteraction
│   └── assets/                          # Bộ lọc quảng cáo, biểu tượng vector SVG, bộ giải ytsolver
├── docs/ARCHITECTURE.md                 # Tài liệu kiến trúc chi tiết & nguyên tắc thiết kế module
├── scripts/                             # Công cụ sinh bộ biểu tượng chuẩn từ ảnh gốc thương hiệu
├── build_velo_apk.py                    # Trình điều phối kiểm thử, biên dịch DEX, đóng gói & ký APK
├── verify_velo_apk.py                   # Bộ kiểm định bảo mật & chất lượng đóng gói 8 cổng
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
3. **Không cấp phát đối tượng trong hàm vẽ (`onDraw` / `draw`):** giữ tốc độ khung hình 60/120fps ổn định cho mọi hiệu ứng cực quang và sóng âm.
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
