# Changelog

## v1.0.9 (2026-12-11)

- Nút "Ủng hộ" chuyển ra trang chủ, nằm ngay cạnh nút Đăng nhập Google: chạm để mở mã VietQR MBBank, sao chép số tài khoản hoặc lưu mã QR vào Ảnh. Bỏ mục "Ủng hộ tác giả" trong Cài đặt.

## v1.0.8 (2026-12-11)

- Cài đặt có thêm mục "Ủng hộ tác giả" ngay dưới mục Tài khoản Google: mã VietQR MBBank để quét bằng ứng dụng ngân hàng, sao chép số tài khoản hoặc lưu mã QR vào Ảnh.

## v1.0.7 (2026-12-11)

Giao diện "Velo Warp":
- Trang tab mới có nền chiều sâu (đen xanh khi tối, xám băng khi sáng), hào quang "thở" chậm sau logo và các tia sáng mảnh tỏa về bốn góc; lớp sáng lệch nhịp nhẹ khi cuộn. Vẽ trực tiếp bằng gradient, không thêm ảnh; hào quang ngừng chạy khi bị che, khi tắt hiệu ứng hoặc khi bật tiết kiệm pin.
- Chạm ô tìm kiếm: hào quang và tia sáng phóng ra rồi tắt dần trong 180 ms, quay lại khi đóng tìm kiếm.
- Đổi tab: tab cũ lùi về sau, tab mới lướt vào; vệt sáng mảnh quét ngang mép trang khi đổi tab hoặc bắt đầu tải trang.
- Mở cài đặt, tệp tải xuống, kho mật khẩu: màn hình phía sau thu nhỏ nhẹ và lùi sang trái, trở lại khi nhấn Quay lại. Bảng chọn từ dưới lên làm trang phía sau lùi nhẹ.
- Đường cong chuyển động mới: bứt tốc ngay đầu, hãm êm ở cuối.
- Trang tab mới có trời sao lấp lánh và mưa sao băng rơi chéo (0,4–1,2 giây một vệt, thỉnh thoảng 2–3 vệt cùng lúc).

Thanh địa chỉ và thanh công cụ:
- Tự ẩn khi cuộn xuống đọc trang, vuốt lên là hiện lại; trang trượt cùng thanh nên nội dung không bị giật. Bật/tắt trong Cài đặt ("Tự ẩn thanh địa chỉ khi đọc trang").
- Thiết kế lại gọn hơn: thanh thấp hơn, ô địa chỉ dạng viên thuốc có viền mảnh, tên trang ở giữa, biểu tượng nhỏ gọn.
- Tự ẩn hoạt động cả trên trang cuộn trong khung riêng (trang dạng ứng dụng, mạng xã hội, diễn đàn); trang tự cuộn (chat, bảng tin chạy) không làm ẩn thanh.
- Thanh gộp (ở trên hoặc ở dưới) giờ là: Quay lại | ô địa chỉ | Trang chủ | Tab | Menu; ô địa chỉ ngắn lại để nhường chỗ nút Quay lại (Tiến tới nằm trong Menu).
- Bố cục mới "Một thanh gộp ở dưới": nút và ô địa chỉ chung một thanh ở cuối màn hình. Ba lựa chọn trong Cài đặt → Vị trí thanh công cụ; ai đang dùng kiểu thanh dưới cũ được chuyển sang thanh gộp ở dưới.

Tải xuống:
- Tệp từ 4 MB tải song song 4–8 luồng khi máy chủ cho phép, luồng đứt tự nối lại từ chỗ dừng; máy chủ không hỗ trợ thì tự tải một luồng như cũ. Thông báo hiện số luồng đang chạy.

Trình duyệt mặc định:
- Velo khai báo đầy đủ là trình duyệt web với hệ thống và có mục "Trình duyệt mặc định" trong Cài đặt để đặt Velo mở mọi liên kết.

## v1.0.6 (2026-12-11)

Tải xuống:
- Velo tự tải tệp bằng kết nối của chính nó thay cho trình tải của hệ thống: tải được cả khi bật DNS bảo mật (trước đây mọi lượt tải bị treo) và trên máy hạn chế trình tải hệ thống. Vẫn có thông báo tiến trình, tệp lưu vào thư mục Download.
- Tải lỗi giờ báo rõ lý do (ví dụ mã lỗi HTTP của máy chủ) thay vì im lặng.
- Tệp do trang tự tạo (blob: — xuất ảnh, PDF, bảng tính…) không còn hỏng khi trang hủy dữ liệu ngay sau khi bấm tải, và được lưu đúng tên trang đặt.

Vuốt để làm mới:
- Chỉ làm mới khi chính trang đã ở đầu và không cuộn thêm được: trang có khung cuộn riêng (chat, danh sách, ứng dụng web) cuộn bình thường, không bị tải lại nhầm.
- Kéo xuống rồi vuốt ngược lên là hủy làm mới; cử chỉ không còn bị giành khỏi trang.

Trang web:
- Sửa lỗi các đoạn mã chạy từ đầu trang không bao giờ được nạp (WebView đặt tên tính năng khác): nhận diện video trong khung nhúng và hỗ trợ đăng nhập Google giờ thực sự hoạt động.

## v1.0.5 (2026-12-11)

Biểu tượng mới:
- Logo Velo mới (nền đá cẩm thạch đen, chữ VELO) cho biểu tượng ứng dụng, biểu tượng tròn, biểu tượng thích ứng, trang tab mới, lối tắt màn hình chính và danh sách ứng dụng gần đây.
- Lối tắt Velo đã ghim từ bản cũ tự đổi sang logo mới.

Menu ⋮:
- Dạng lưới biểu tượng 4 cột thay cho danh sách dọc; mục đang bật (trang cho máy tính, làm tối trang, đang dịch) được tô màu, số quảng cáo đã chặn hiện trên biểu tượng.

Video:
- Trình phát nhúng trong khung của trang khác (đa số trang xem phim) giờ cũng có nhấn giữ 2×, vuốt tua, thanh nổi (tốc độ, tải về, toàn màn hình) và được nhận diện để tải.
- Tải video gửi đúng trang gốc của trình phát, đỡ lỗi bị từ chối tải.
- Nút toàn màn hình trên thanh nổi dùng toàn màn hình của chính trang nên phát được mọi định dạng trang phát được.
- Trình phát Cinema gặp luồng không đọc được thì tự quay về phát tiếp trên trang tại đúng vị trí, không còn báo lỗi giải mã.

Tải lại trang:
- Sửa lỗi app tự tắt rồi mở lại (và tải lại mọi trang) khi DNS bảo mật đang bật: dịch vụ DNS đóng kết nối ngay trên luồng giao diện.
- Khi hệ thống tắt bộ hiển thị trang để lấy bộ nhớ, Velo dựng lại đúng tab đó thay vì cả app bị tắt.
- Mở lại app sau khi hệ thống dọn bộ nhớ: về đúng tab đang xem, giữ lịch sử Quay lại, không mở thêm tab trùng với liên kết lúc đầu.
- Tab được khôi phục (mở lại app, tab nền bị cho ngủ) lấy trang từ bộ nhớ đệm nếu có, không tải lại toàn bộ từ mạng. Máy nhiều RAM giữ 6 tab chạy nền thay vì 4.

DNS bảo mật:
- Nút kiểm tra giờ kiểm tra đúng đường DNS mà trang web dùng (trước đây chỉ thử kết nối tới nhà cung cấp nên có thể báo thành công dù DNS bảo mật chưa chạy).
- Thêm nút mở trang kiểm tra của Cloudflare; thẻ DNS ở trang tab mới báo "Chưa chạy" khi đã bật nhưng chưa hoạt động.

## v1.0.4 (2026-12-11)

Nghe nhạc & xem video (⋮ → "Âm thanh & phát nhạc"):
- Hẹn giờ tắt nhạc: 15 / 30 / 60 phút hoặc "Hết bài này". Giờ tắt hiện trên thông báo điều khiển nhạc; hết giờ thì tạm dừng mọi tab đang phát.
- Tốc độ phát 0.75× – 2× cho nhạc/video của trang.
- Khuếch đại âm lượng 125% / 150% có bộ giới hạn chống rè. Chỉ áp dụng cho nguồn âm thanh mà trang cho phép xử lý; trang chặn thì Velo báo và giữ nguyên âm thanh gốc.
- "Chỉ nghe tiếng": ẩn hình video, YouTube chuyển về chất lượng hình thấp nhất để đỡ tốn dữ liệu và pin.
- Nhấn giữ trên video đang phát để xem nhanh 2×, thả tay về tốc độ cũ. Thanh nổi của video có thêm nút đổi tốc độ (1× → 1.25× → 1.5× → 2× → 0.75×).

Thao tác tab:
- Vuốt ngang trên thanh địa chỉ hoặc thanh dưới để chuyển sang tab bên cạnh (trái = tab sau, phải = tab trước).
- Đóng tab hiện thanh "Hoàn tác" trong 5 giây; mở lại đúng vị trí cũ và cuộn về chỗ đang đọc.
- Nhấn giữ liên kết: thêm "Mở trong tab nền". Nhấn giữ ảnh: "Xem hình ảnh trong tab mới", "Sao chép địa chỉ hình ảnh".

Đọc báo:
- Chế độ đọc (⋮ → "Chế độ đọc"): chỉ giữ tiêu đề, nội dung và ảnh của bài; nền Giấy ấm / Đen OLED / Sáng, chỉnh cỡ chữ.
- Đọc bài thành tiếng bằng giọng đọc của máy (ưu tiên tiếng Việt), tô sáng và tự cuộn theo đoạn đang đọc, chạm một đoạn để đọc từ đó, tốc độ 0.8× – 1.5×.
- Lưu trang (⋮ → "Lưu trang & ngoại tuyến"): lưu PDF qua hộp thoại in của hệ thống, hoặc lưu bản ngoại tuyến để đọc khi không có mạng; danh sách "Trang đã lưu ngoại tuyến" mở/xoá được. Tab ẩn danh chỉ lưu PDF.

Chặn quảng cáo:
- "Ẩn phần tử trên trang": chạm vào hộp quảng cáo/khung nổi, chọn Rộng hơn/Hẹp hơn rồi Ẩn. Velo nhớ theo tên miền và ẩn ngay từ lần tải sau; có "Hoàn tác". Quy tắc nằm trong Chặn quảng cáo → Quy tắc riêng, sửa hoặc xoá được. Tab ẩn danh chỉ ẩn tạm thời.

Khác:
- Sửa script build: lớp tài nguyên R giờ được biên dịch theo đúng tên gói.

## v1.0.3 (2026-12-11)

Mượt hơn:
- Chuyển tab và mở trình chuyển tab không còn vẽ lại cả trang để chụp ảnh: ảnh xem trước được chụp khi trang tải xong và máy rảnh (Android 8+ sao chép thẳng từ màn hình), mỗi tab dùng lại một ảnh.
- Trình chuyển tab chỉ cập nhật thẻ thay đổi thay vì dựng lại toàn bộ; vuốt ngang để đóng thẻ, các thẻ sau tự dồn lên.
- Trang chủ chỉ dựng lại khi lối tắt, giao diện hoặc tài khoản thay đổi; số quảng cáo đã chặn cập nhật riêng.
- Ô địa chỉ mở ngay: dấu trang, lịch sử, tìm kiếm được nạp sẵn ở nền, không chờ khi đang đồng bộ; lọc gợi ý chạy nền khi dữ liệu lớn.
- Nền cửa sổ theo màu của Velo, không còn nháy trắng khi mở app ở chế độ tối.
- Màn hình Chặn quảng cáo hiện thời gian nạp quy tắc lúc mở app để đo trên máy thật.

Hiệu ứng chuyển tiếp đồng bộ:
- Một bộ thời lượng và đường cong chung cho toàn app; Cài đặt → "Hiệu ứng chuyển động": Đầy đủ / Giảm / Tắt. Tắt hiệu ứng của hệ thống thì mọi thứ hiện ngay.
- Ô địa chỉ hiện dần, khung nhập trượt xuống, gợi ý hiện lần lượt; menu ba chấm phóng ra từ góc nút menu; trình chuyển tab hiện dần, chọn thẻ thì thẻ phóng to thành trang.
- Chuyển tab không chớp trắng: ảnh tab đích che màn hình đến khi trang vẽ xong khung đầu tiên.
- Thanh tiến trình chạy mượt và mờ dần khi tải xong.
- Cài đặt, Tải xuống, DNS, Chặn quảng cáo, Đồng bộ, Mật khẩu: trượt vào từ phải, có hiệu ứng khi vuốt quay lại (Android 14+).
- Hộp thoại đáy mới (trượt lên, kéo xuống để đóng) cho menu nhanh của tab, xác nhận tải xuống và lưu mật khẩu; các bảng đáy cũ cũng trượt lên.
- Nút và ô ở trang chủ thu nhỏ nhẹ khi chạm; đổi Sáng/Tối trong app thì màu chuyển dần.

Kho mật khẩu (Cài đặt → Mật khẩu):
- Mã hoá AES-256-GCM trên máy; khoá kho được bọc bằng mật khẩu chính (Argon2id 19 MiB, t=2) gắn với email, bằng mã khôi phục 24 ký tự, và bằng khoá phần cứng của máy để mở hằng ngày bằng vân tay. Thêm vân tay mới vào máy thì phải nhập lại mật khẩu chính.
- Hỏi lưu mật khẩu khi đăng nhập trên trang HTTPS (Lưu / Không phải bây giờ / Không bao giờ cho trang này); tab ẩn danh không hỏi.
- Chạm vào ô mật khẩu → chọn tài khoản → xác thực vân tay → điền. Chỉ điền đúng trang đã lưu (giao thức, tên miền, cổng), không điền vào trang HTTP hay khung nhúng của trang khác.
- Màn hình kho chặn chụp màn hình; tìm, xem, sửa, xoá; sao chép tự xoá sau 30 giây; tạo mật khẩu mạnh; nhập từ tệp CSV; tự khoá sau 5 phút hoặc khi tắt màn hình.
- Sao lưu kho qua Drive chưa có trong bản này.

## v1.0.1 (2026-12-10)

- Sao lưu & khôi phục lên Google Drive không cần đăng nhập: lịch sử duyệt web, lịch sử tìm kiếm và dấu trang. Có nút "Sao lưu ngay" và "Khôi phục từ bản sao lưu".
- Lưu lịch sử tìm kiếm (từ thanh địa chỉ và trang kết quả tìm kiếm), hiện lại trong gợi ý khi gõ; xoá cùng lịch sử duyệt web.
- Đăng nhập Google: nếu Google từ chối ("trình duyệt có thể không an toàn"), Velo tự thử lại bằng chế độ tương thích và ghi nhớ chế độ dùng được; đăng nhập từ tab thường bị từ chối sẽ chuyển sang màn hình đăng nhập của Velo rồi quay lại trang cũ.
- Sửa lỗi màn hình đăng nhập Google có thể kẹt khi không lấy được email tài khoản.
- Thông báo phiên bản mới: popup tự hiện khi có bản cập nhật (kiểm tra tối đa 6 giờ/lần), có "Cập nhật ngay", "Để sau", "Bỏ qua bản này".
- Máy Honor/Huawei có thể hiện biểu tượng NetEase cho ứng dụng (chủ đề của máy đổi biểu tượng theo mã gói). Lần mở đầu tiên sau khi cập nhật Velo đề nghị thêm lối tắt "Velo" mang đúng biểu tượng Velo ra màn hình chính; làm lại được trong Cài đặt → "Thêm biểu tượng Velo ra màn hình chính".
- Sao lưu an toàn hơn: không ghi đè tệp sao lưu trên Google Drive khi không đọc được tệp (mất mạng, lỗi Drive) hoặc khi tệp đã chọn không phải bản sao lưu Velo.

## v1.0.0 (2026-12-10)

- Bản đầu tiên với mã gói `com.netease.cloudmusic` (để máy Honor/Huawei áp dụng hiệu ứng âm thanh, âm trầm cho ứng dụng).
- Toàn bộ tính năng của Velo 1.0.9: giao diện mới, dịch trang web, YouTube như ứng dụng, phát nhạc/video nền có điều khiển trên thanh thông báo, PiP mượt, chặn quảng cáo, DNS bảo mật, tải video.
- Cập nhật trong ứng dụng lấy bản mới từ kho này.
- Đây là ứng dụng riêng, cài song song được với Velo bản thường (dữ liệu không dùng chung).
