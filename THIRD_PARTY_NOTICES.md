# Thông báo Bản quyền & Thành phần Mã nguồn mở Bên thứ ba

**Dự án:** Velo Browser (`com.velo.browser`)  
**Tác giả & Chủ sở hữu bản quyền:** Copyright (C) 2026 `hungnq131193-ux`  
**Giấy phép chính của dự án:** GNU General Public License v3.0 hoặc mới hơn (`SPDX-License-Identifier: GPL-3.0-or-later`) — xem toàn văn tại tệp [LICENSE](LICENSE).

---

## 1. Phạm vi Cấp phép Mã nguồn Velo Browser

Toàn bộ mã nguồn gốc của **Velo Browser** (bao gồm 128 module Java thuần trong `app/src/com/velo/browser/`, hệ thống giao diện cực quang, Trợ lý ảo cá nhân Velo AI, Phòng chỉnh âm XDPER DSP, trình phát video toàn màn hình, trình tải đa luồng, công cụ DNS-over-HTTPS nội bộ, kho mật khẩu mã hóa, tập lệnh đóng gói/kiểm định và 37 bộ kiểm thử tự động trong `app/test/`) thuộc bản quyền của tác giả `hungnq131193-ux` và được phát hành theo giấy phép **GNU General Public License v3.0 (GPL-3.0)**.

Khi phân phối lại hoặc phát triển bản phái sinh từ Velo Browser, bạn cần:
- Giữ nguyên thông báo bản quyền gốc và tệp [LICENSE](LICENSE) đi kèm;
- Công bố đầy đủ mã nguồn tương ứng theo cùng điều khoản giấy phép **GPL-3.0**;
- Ghi rõ các thay đổi đã thực hiện so với mã nguồn gốc.

---

## 2. Danh mục Thành phần Mã nguồn mở Bên thứ ba Đóng gói Kèm

Velo Browser được xây dựng theo triết lý **Zero External Runtime Dependencies** (không sử dụng thư viện `.jar`/`.aar` bên ngoài). Các tệp dữ liệu và giao diện cầu nối nhỏ dưới đây được tích hợp hợp lệ và giữ nguyên thông tin giấy phép gốc trong từng tệp:

| Thành phần | Đường dẫn trong kho mã | Tác giả / Nguồn gốc | Giấy phép SPDX | Ghi chú |
|---|---|---|---|---|
| **yt-dlp-ejs** | `app/assets/ytsolver/core.min.js`, `lib.min.js` | Nhóm phát triển `yt-dlp/ejs` (`github.com/yt-dlp/ejs`) | `Unlicense` | Bộ giải mã chữ ký luồng phát YouTube cục bộ; toàn văn tiêu đề giấy phép nằm ở đầu tệp. |
| **astring** (v1.9.0) | `app/assets/ytsolver/lib.min.js` | Copyright (c) 2015 David Bonnet (`github.com/davidbonnet/astring`) | `MIT` | Bộ sinh mã JavaScript từ cây cú pháp ESTree; toàn văn thông báo bản quyền giữ nguyên ở đầu `lib.min.js`. |
| **meriyah** (v7.4.2) | `app/assets/ytsolver/lib.min.js` | Copyright (c) 2019–nay KFlash & cộng sự (`github.com/meriyah/meriyah`) | `ISC` | Bộ phân tích cú pháp JavaScript hiệu năng cao; toàn văn thông báo bản quyền giữ nguyên ở đầu `lib.min.js`. |
| **WebView Support Boundary** | `app/src/org/chromium/support_lib_boundary/*.java` | The Android Open Source Project | `Apache-2.0` | 4 giao diện cầu nối phản chiếu tối giản cho `addDocumentStartJavaScript` của WebView hệ thống (tương thích một chiều với GPL-3.0). |
| **Bộ quy tắc Khiên Velo** | `app/assets/shields_rules.txt` | The EasyList Authors (`easylist.to`), dự án NoCoin & cộng đồng bộ lọc tiếng Việt | `GPL-3.0-or-later` / `CC-BY-SA-3.0` / `MIT` | Bộ quy tắc chặn quảng cáo, trình theo dõi và mã đào tiền ảo; tiêu đề nguồn & đường dẫn giấy phép ghi ở đầu tệp. |

---

## 3. Dịch vụ Trực tuyến & API Tùy chọn (Do Người dùng Chủ động Kích hoạt)

Velo Browser **không thu thập dữ liệu đo từ xa (Zero Telemetry)** và không vận hành máy chủ trung gian thu thập nội dung duyệt web của người dùng:

- **Google Gemini API (`generativelanguage.googleapis.com`)**: Chỉ hoạt động khi người dùng chủ động nhập khóa API cá nhân từ Google AI Studio. Khóa được mã hóa bằng khóa phần cứng **AES-256-GCM** trong `AndroidKeyStore` trên thiết bị và kết nối trực tiếp tới máy chủ Google theo điều khoản dịch vụ của Google AI Studio / Gemini API.
- **Nguồn dữ liệu trực tuyến của Trợ lý Velo** (chỉ truy vấn trực tiếp từ thiết bị khi người dùng bật *Tìm trên web* và đặt câu hỏi liên quan): dự báo thời tiết từ **Open-Meteo** (`CC BY 4.0`), tóm tắt bách khoa từ **Wikipedia Tiếng Việt** (`CC BY-SA 4.0`), kết quả tìm kiếm công khai từ **DuckDuckGo**, nguồn tin RSS công khai của các báo điện tử Việt Nam và các bảng giá thị trường công khai.
- **Đồng bộ Google Drive (Tùy chọn)**: Chỉ kết nối vào thư mục dữ liệu ứng dụng riêng của tài khoản Google mà người dùng chủ động đăng nhập trên máy.
