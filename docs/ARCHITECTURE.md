# Kiến trúc Velo

Velo là ứng dụng Android viết bằng Java thuần (không AndroidX, không thư viện ngoài), gói `com.netease.cloudmusic`.
Mỗi phần nằm trong một lớp riêng; màn hình trình duyệt chỉ ghép chúng lại.

## Màn hình trình duyệt

`VeloBrowserActivity` giữ danh sách tab, WebView và bố cục. Các việc riêng được giao cho:

| Lớp | Việc |
| --- | --- |
| `BarsAutoHider` | Tự ẩn / hiện thanh địa chỉ và thanh công cụ khi cuộn |
| `ToolbarSwipeController` | Cử chỉ bắt đầu trên thanh: vuốt ngang → `TabCarousel`, vuốt khỏi mép thanh → `TabStrip` |
| `TabCarousel` | (1.1.4) Băng chuyền đổi tab: trang đi 1:1 theo ngón tay, ảnh tab bên cạnh vẽ trong overlay, spring khi thả; đổi tab thật dưới tấm phủ cùng ảnh |
| `TabStrip` | (1.1.4) Dải ảnh tab: rê ngón chọn, thả để mở; chỉ thêm vào màn hình khi đang mở |
| `CapsuleBar` | (1.1.4) Các phần tự vẽ của thanh địa chỉ: chấm vị trí tab, viền tiến trình (`Ring`), biểu tượng trang (`Badge`), ô đọc thu gọn (`Island`) |
| `PlusMenu` | (1.1.4) Menu khi giữ nút +: giữ‑rê‑thả hoặc chạm |
| `PageTintController` + `PageTint` | Màu thanh theo trang (theme-color, đầu trang, nền trang), chuyển màu mượt |
| `VeloYoutubeHd` | Chất lượng YouTube (tối đa theo Cài đặt, dữ liệu di động 720p) |
| `VeloWordmark` | Chữ VELO dạng vector từ `assets/velo_wordmark.svg` cho trang chủ |
| `FullscreenVideoLayer` | Video toàn màn hình: độ sáng, âm lượng, tua, chạm 2 lần ±10 s, khóa, xoay, tốc độ |
| `PageDownloads` | Tải tệp từ trang (liên kết thường, `data:`, `blob:`), ghi tệp ngoài luồng giao diện |
| `VeloDesktopMode` | Trang web cho máy tính (User-Agent, khung 1024 px, thu nhỏ vừa màn hình) |
| `TranslateBar` | Thanh trạng thái khi dịch trang |
| `MemoryGuard` | Chính sách trả bộ nhớ khi Android báo thiếu RAM (`onTrimMemory`) |
| `SettingsKit` + `SettingsSpec` | (1.1.5) Màn hình Cài đặt: ngăn kéo kéo‑để‑mở (`Drawer`/`Header`), hàng cài đặt, nút trượt nhiều nấc, thẻ chọn, ô chọn vị trí thanh; toán kéo/thả và tìm kiếm không dấu ở `SettingsSpec` |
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

## Capsule Bar và băng chuyền tab (1.1.4)

- Thanh tiến trình tải vẫn là `ProgressBar` (mọi lời gọi `VeloMotion.progressTo` giữ nguyên); nó được đặt chồng lên ô địa chỉ trong `capsuleFrame` với drawable `CapsuleBar.Ring`, nhận `setLevel` và vẽ đoạn viền tương ứng. Ở chế độ YouTube nó trở lại thành dải 2dp với tia laser.
- Băng chuyền không thêm view: khung trang (`viewportContainer`) được dịch và thu nhỏ, bo góc bằng outline; tab bên cạnh là `TabCarousel.Peek` trong overlay của cột thanh. Khi thả, spring (`VeloMotionSpec.springStep`, dừng ngay khi chạm đích bằng `carouselClamp`) chạy bằng `postOnAnimation`; tới nơi thì `switchToTab` chạy với `carouselCommitting` (chỉ phủ ảnh tab cho tới khi WebView vẽ xong, không slipstream, không gleam).
- Toán cử chỉ (ngưỡng, quyết định chuyển, spring, ánh xạ dải tab, cửa sổ chấm) nằm trong `VeloMotionSpec` và được test trên JVM (`Velo114FeaturesTest`).

## Cài đặt (1.1.5)

- `VeloSettingsActivity` chỉ ghép: thẻ đầu trang, ô tìm kiếm, 7 `SettingsKit.Drawer`. Thêm cài đặt mới = thêm một hàng (`toggle`/`choice`/`link`) vào đúng ngăn và một dòng trong `refreshSummaries()`.
- Tiêu đề ngăn giữ cử chỉ từ lúc chạm (`requestDisallowInterceptTouchEvent(true)`); kéo đúng hướng thì kéo ngăn, kéo ngược hướng thì trả lại cho ScrollView để cuộn trang.
- Ngăn đang mở dùng chiều cao `WRAP_CONTENT` (nội dung đổi vẫn đúng); chỉ khi đang kéo/chạy hoạt ảnh mới đặt chiều cao theo tiến độ.
- `onResume` không dựng lại màn hình: chỉ chạy các `refreshers` cập nhật dòng trạng thái.
- Hiệu ứng ở `SettingsFx`: `Aurora` (nền, đổi màu theo ngăn đang mở, 30 khung/giây, dừng khi tắt chuyển động hoặc rời màn hình) và `Sparks` (lớp phủ không nhận chạm; pháo sáng khi bật/tắt công tắc, mở ngăn). Không cấp phát trong `onDraw`.
- Màn hình sáng khi xem video: mọi thay đổi trạng thái phát đi qua `VeloVideoBridge.setPlaying` → `onVideoPlayingChanged` → `VeloBrowserActivity.syncKeepScreenOn()`.

## Bộ nhớ đệm, nhớ theo trang, đọc/xem tiếp (1.1.6)

| Module | Vai trò |
|---|---|
| `VeloCacheJanitor` | Tự dọn khi Velo vào nền (≤ 12 giờ/lần, `onStop`, không ẩn danh): tệp tạm tải xuống/OTA, `WebView.clearCache` khi bộ nhớ đệm vượt giới hạn theo dung lượng trống (48/128/256 MB), `WebStorage.deleteOrigin` cho trang ≥ 25 MB không mở 45 ngày (giữ cookie, tab mở, dấu trang, lối tắt, Google/YouTube; cần lịch sử dài hơn 45 ngày). Chính sách là hàm thuần (test JVM). |
| `SettingsTank` | Bình chất lỏng đo bộ nhớ đệm trong Cài đặt: sóng + bọt khi mức đổi, rồi đứng yên (không vẽ thêm khung hình). |
| `CapsuleBar.Island` | Vệt sáng tiến độ đọc chạy quanh viền đảo (`BARS_SCROLL_JS` gửi ‰ qua `__veloBars.p`, rAF). |
| `TabSwitcherView` | Thẻ tab đang ngủ (`webView == null`): ảnh nhạt màu + nhãn "Đang ngủ". |
| `VeloSiteRules` (1.1.6) | Thêm cỡ chữ (`textZoom`, 70–200 %) và lựa chọn Tối trang riêng cho từng trang (`darkOverride`), lưu theo tên miền đăng ký. |
| `ReadingPositions` | "Đọc tiếp": ‰ đã đọc của mỗi trang (≤ 300 trang, ≤ 30 ngày), cuộn lại khi trang mở lại ở đầu. |
| `ContinueWatching` | "Xem tiếp": video xem dở từ báo cáo media session (mỗi 15 s khi đang phát), hàng thẻ trên trang chủ. |
| `MemoryGuard.shouldSleepIdleTab` | Tab tự ngủ sau 30 phút không dùng (khi chuyển tab và khi vào nền). |
| `VeloUpdateManager` | OTA đối chiếu SHA-256 `digest` của tệp phát hành GitHub. |
| `VeloXhrRelay.DIRECT_HOSTS` | Trang lớn không cần relay X-Requested-With: đi thẳng WebView. |

- Vị trí đọc và "Xem tiếp" không bao giờ được ghi ở tab ẩn danh; video tắt tiếng tự phát không vào "Xem tiếp".
- `BARS_SCROLL_JS` luôn được chèn (để đo tiến độ đọc); thanh chỉ phản ứng khi bật Tự ẩn thanh.
- Test: `Velo116FixesTest` (sửa lỗi + dọn cache), `Velo116UpgradesTest` (nhớ theo trang, đọc/xem tiếp, tìm tab, tab ngủ, OTA, XHR).

## Hiệu ứng sáng tạo (1.1.7)

| Module | Vai trò |
|---|---|
| `PlayFxSpec` | Toán thuần (test JVM `Velo117FxTest`): cổng bật, nhịp chia bài, nghiêng thẻ, quỹ đạo mảnh vỡ/pháo giấy, vệ tinh, màu mực, nghiêng máy, kim đồng hồ, bán kính nhật thực/nhuộm màu. |
| `VeloPlayFx.Particles` | Drawable trong `ViewOverlay` của view chủ: mảnh thẻ tab (ảnh chụp ½ kích thước, 6×7 mảnh), "vệt ma" ẩn danh, pháo giấy. Tự gỡ khi hết. |
| `VeloPlayFx.Eclipse` | Bóng tối khép lại (màn thường, giữ tới `onStop`) và mở ra (màn ẩn danh, `EXTRA_ECLIPSE`, kể cả `onNewIntent`). |
| `VeloPlayFx.Dye` | `consumeThemeFade`: ảnh cũ với lỗ loang hình mực (`Path` INVERSE_WINDING, 72 điểm, dựng lại mỗi khung không cấp phát). |
| `VeloPlayFx.ClockView` / `Tilt` | Đồng hồ kim trên trang chủ (một lần mỗi phút); cảm biến trọng lực `SENSOR_DELAY_UI`, chỉ bật khi trang chủ đang "thở" (hiện, có focus, chuyển động Đầy đủ). |
| `VeloPlayFx.energyIcon` | Large icon của thông báo tải: logo + vòng tiến trình, vẽ lại mỗi 2 %. `downloadFinished` → pháo giấy nếu màn trình duyệt đang ở trước (`Celebrator`, gỡ ở `onPause`). |

- Cổng chung `VeloPlayFx.on(ctx)` = công tắc "Hiệu ứng sáng tạo" (`play_fx_v117`) và chuyển động Đầy đủ. Tắt là mọi đường đi như 1.1.6.
- `ViewPropertyAnimator` giữ `startDelay` giữa các lần gọi: sau khi chia bài, thẻ đặt lại `setStartDelay(0)` để hoạt ảnh đóng/kéo không bị trễ.
- Đóng thẻ tab đọc lại vị trí thẻ lúc hoạt ảnh kết thúc (`CardHolder.liveIndex()`), không dùng chỉ số lúc bắt đầu.

## Quy tắc khi thêm tính năng

1. Tính năng mới là một lớp riêng với `Host` nhỏ; `VeloBrowserActivity` chỉ tạo và gọi nó.
2. Không tạo `new Thread` / thread pool riêng: dùng `VeloExecutors` (bộ test kiểm tra điều này).
3. Không đọc/ghi đĩa hay mạng trên luồng giao diện.
4. Phần tính toán thuần (không cần Android) để dạng hàm `static` và viết test JVM trong `app/test`.
