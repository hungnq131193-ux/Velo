# Kiến trúc Velo

Velo là ứng dụng Android viết bằng Java thuần (không AndroidX, không thư viện ngoài), gói `com.netease.cloudmusic`.
Mỗi phần nằm trong một lớp riêng; màn hình trình duyệt chỉ ghép chúng lại.

## Màn hình trình duyệt

`VeloBrowserActivity` giữ danh sách tab, WebView và bố cục. Các việc riêng được giao cho:

| Lớp | Việc |
| --- | --- |
| `BarsAutoHider` | Tự ẩn / hiện thanh địa chỉ và thanh công cụ khi cuộn |
| `ToolbarSwipeController` | Vuốt ngang trên thanh để đổi tab |
| `PageTintController` + `PageTint` | Màu thanh theo trang (theme-color, đầu trang, nền trang), chuyển màu mượt |
| `VeloYoutubeHd` | Chất lượng YouTube (tối đa theo Cài đặt, dữ liệu di động 720p) |
| `VeloWordmark` | Chữ VELO dạng vector từ `assets/velo_wordmark.svg` cho trang chủ |
| `FullscreenVideoLayer` | Video toàn màn hình: độ sáng, âm lượng, tua, chạm 2 lần ±10 s, khóa, xoay, tốc độ |
| `PageDownloads` | Tải tệp từ trang (liên kết thường, `data:`, `blob:`), ghi tệp ngoài luồng giao diện |
| `VeloDesktopMode` | Trang web cho máy tính (User-Agent, khung 1024 px, thu nhỏ vừa màn hình) |
| `TranslateBar` | Thanh trạng thái khi dịch trang |
| `MemoryGuard` | Chính sách trả bộ nhớ khi Android báo thiếu RAM (`onTrimMemory`) |
| `VeloActionLight` | Ánh sáng hành động (1.1.3): viền chạy sáng `OrbitBorder`, sóng `Shockwave`, dải mép `EdgeGlow`, cột mức `LevelColumn`, tia tải trang `LaserProgress` |

Mỗi lớp nhận một `Host` (interface) để đọc trạng thái / view của màn hình, nên sửa một phần không đụng phần khác.

## Nền tảng chung

| Lớp | Việc |
| --- | --- |
| `VeloExecutors` | Nơi duy nhất chạy việc nền: `io()` (2 luồng), `net()` (4 luồng), `idle()` (1 luồng ưu tiên thấp), `startLong()` cho vòng lặp dài (tải tệp, DNS). Mọi tác vụ được bọc để ghi lỗi thay vì làm sập app. |
| `VeloCrashLog` | Ghi lỗi sập vào `files/crash/`; lần mở sau hỏi người dùng có muốn gửi báo cáo không |
| `BrowserStorage` | Lịch sử, tab, dấu trang, tải xuống… Đọc một lần rồi giữ trong bộ nhớ; thay đổi được gộp và ghi xuống đĩa sau 0,8 s hoặc khi app vào nền |
| `ShieldsEngine` + `ShieldsMatcher` | Chặn quảng cáo. Bộ lọc được dịch một lần và lưu dạng nhị phân (`shields_index.bin`); các lần mở sau đọc bản này thay vì phân tích lại 3 MB văn bản |

## Ánh sáng hành động (1.1.3)

- Mọi lớp sáng là `Drawable` gắn làm foreground của view hoặc vào `ViewOverlay` (`VeloActionLight.attach`): không thêm view, không đổi bố cục, không bắt chạm.
- Paint, Shader, Path tạo khi đổi kích thước hoặc đổi màu; mỗi khung hình chỉ dịch ma trận của shader hoặc canvas (test chặn `new` trong `draw`).
- Một lớp chỉ xin khung hình tiếp (`invalidateSelf`) khi ánh sáng còn đang tắt dần; tách khỏi cửa sổ là mất callback nên vòng vẽ tự dừng. Không timer, không animator chạy tự do.
- Toán thời gian (attack 100 ms / decay 340 ms, vòng 420 ms, ánh kim 650 ms, sóng 520 ms…) nằm trong `VeloMotionSpec` để test trên JVM.
- Chỉ chạy khi bật "Hiệu ứng ánh sáng động" và chuyển động ở mức Đầy đủ (`VeloActionLight.enabled`). Màu sáng lấy từ màu trang qua `VeloMotionSpec.photonTone` (giữ sắc độ, giới hạn độ bão hòa/độ sáng).

## Quy tắc khi thêm tính năng

1. Tính năng mới là một lớp riêng với `Host` nhỏ; `VeloBrowserActivity` chỉ tạo và gọi nó.
2. Không tạo `new Thread` / thread pool riêng: dùng `VeloExecutors` (bộ test kiểm tra điều này).
3. Không đọc/ghi đĩa hay mạng trên luồng giao diện.
4. Phần tính toán thuần (không cần Android) để dạng hàm `static` và viết test JVM trong `app/test`.
