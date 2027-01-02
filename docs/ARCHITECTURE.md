# Kiến trúc Velo

Velo là ứng dụng Android viết bằng Java thuần (không AndroidX, không thư viện ngoài), gói `com.velo.browser`.
Mỗi phần nằm trong một lớp riêng; màn hình trình duyệt chỉ ghép chúng lại.

## Màn hình trình duyệt

`VeloBrowserActivity` giữ danh sách tab, trạng thái chung và vòng đời Activity. Từ 1.3.4, phần còn lại của màn hình
nằm trong các lớp `Browser*` theo chủ đề. Mỗi lớp nhận Activity qua trường `ui`; Activity gọi lại qua trường ghi trong bảng:

| Lớp (trường) | Việc |
| --- | --- |
| `BrowserTab` | Dữ liệu của một tab |
| `BrowserTabSleep` (`tabSleep`) | Số tab sống, tab ngủ sau 30 phút, mức ưu tiên tiến trình trang |
| `BrowserWebViews` (`webViews`) | Tạo và cấu hình WebView của tab |
| `BrowserPageClient` | `WebViewClient`: yêu cầu mạng, luật chuyển trang, sự kiện tải, lỗi |
| `BrowserChromeClient` | `WebChromeClient`: tiến trình, cửa sổ mới, video toàn màn hình, chọn tệp, quyền |
| `BrowserJumpGuard` (`jumps`) | Cửa sổ bật lên, nhảy trang, mở ứng dụng ngoài |
| `BrowserBars` (`bars`), `BrowserBarColors` (`barColors`), `BrowserFindBar` (`findUi`) | Dựng và xếp thanh công cụ; màu; tìm trong trang |
| `BrowserTabGestures` (`tabGestures`), `BrowserTabMotion` (`tabMotion`), `BrowserThumbs` (`thumbs`) | Cử chỉ đổi tab; chuyển động; ảnh xem trước |
| `BrowserMediaIsland` (`island`) | Đảo đọc / nhạc nền, nút Âm thanh Velo |
| `BrowserMenus` (`menus`), `BrowserPageTools` (`pageTools`) | Menu ⋮ và lệnh; Gemini, đọc to, chế độ đọc, ẩn phần tử |
| `BrowserPageScripts` (`pageScripts`), `BrowserTranslate` (`translate`) | Script, CSS chèn vào trang; dịch trang |
| `BrowserSitePermissions` (`sitePerms`), `BrowserPip` (`pip`) | Quyền camera / micro / vị trí; hình trong hình |

Code mới đặt vào lớp đúng chủ đề; `Velo134Test` báo lỗi nếu `VeloBrowserActivity` vượt 3.000 dòng.

Các thành phần độc lập khác:

| Lớp | Việc |
| --- | --- |
| `BarsAutoHider` | Tự ẩn / hiện thanh địa chỉ và thanh công cụ khi cuộn |
| `ToolbarSwipeController` | Cử chỉ bắt đầu trên thanh: vuốt ngang → `TabCarousel`, vuốt khỏi mép thanh → `TabStrip` |
| `TabCarousel` | (1.1.4) Băng chuyền đổi tab: trang đi 1:1 theo ngón tay, ảnh tab bên cạnh vẽ trong overlay, spring khi thả; đổi tab thật dưới tấm phủ cùng ảnh |
| `TabStrip` | (1.1.4) Dải ảnh tab: rê ngón chọn, thả để mở; chỉ thêm vào màn hình khi đang mở. (1.2.8) Vuốt thẻ lên/xuống — hoặc đẩy ngón đang rê vượt qua hàng thẻ — để đóng tab đó |
| `UndoBar` | (1.2.8) Thanh đen một nút ở cuối màn hình ("Đã đóng tab · Hoàn tác", chặn nhảy trang, DNS bảo mật) |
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

## Gemini, giọng đọc tự nhiên, tải video (1.1.8)

| Module | Vai trò |
|---|---|
| `VeloGemini` | API Gemini chính thức bằng key cá nhân của người dùng (header `x-goog-api-key`, `streamGenerateContent?alt=sse`). Key mã hoá AES-GCM bằng khoá AndroidKeyStore. Chọn mô hình từ `models.list` (cache 24 h), chuỗi ≤ 3 mô hình, 429/404/5xx chuyển mô hình. Cache LRU 40 câu. Hàm thuần: `findKey`, `parseModels`, `modelChain`, `deltaText`, `friendlyError`, `isSensitive`, `buildBody`. |
| `VeloGeminiSheet` | Bảng dưới: kết nối (mở trang cấp key của Google, nhận key từ bộ nhớ tạm khi quay lại, dán tay), gợi ý nhanh, câu trả lời dạng stream, mốc `[mm:ss]` bấm để tua, hỏi tiếp. `render()` thuần. |
| `MiniJson` | Bộ đọc JSON thuần Java (test JVM được, `org.json` của android.jar là stub). |
| `VeloSpeech` | Đọc theo đoạn qua ba tầng: `VeloGeminiTts` (Nữ/Nam miền Bắc + đa ngôn ngữ, 160/600/1500/2500 ký tự) → Google TTS tự nhiên miễn phí không giới hạn (ưu tiên giọng mạng WaveNet/Neural2 `-network` của `com.google.android.tts` qua `synthesizeToFile`, dự phòng tức thì sang `VeloGoogleTts` 3 máy chủ `translate_tts`) → `TextToSpeech` ngoại tuyến (`com.google.android.tts`) khi mất mạng hoặc ở tab ẩn danh / trang nhạy cảm. |
| `VeloGeminiTts` | Giọng Gemini bằng key cá nhân: điều hướng giọng Bắc (Hà Nội) cho tiếng Việt và phát âm bản xứ cho ngoại ngữ qua `speechMetadata.style` (Gemini 3.8+) hoặc khối `DIRECTOR'S NOTES` / `TRANSCRIPT` (2.5/3.1), tự bỏ `languageCode` cố định khi câu pha Việt‑Anh. PCM 24 kHz → WAV. |
| `VeloGoogleTts` | Giọng Google miễn phí không giới hạn: chuẩn hoá từ viết tắt/ký hiệu tiếng Việt (`normalizeForSpeech`), tách câu ≤ 195 ký tự theo mệnh đề và cụm ngôn ngữ, cắt khoảng lặng thừa của MP3 CBR 24 kHz (`global_gain`) và WAV PCM rồi bù đúng nhịp nghỉ tự nhiên (mệnh đề / hết câu / chuyển đoạn / tiêu đề), tự chuyển dự phòng giữa 3 máy chủ Google. |
| `VeloLang` | Nhận diện ngôn ngữ đoạn văn (chữ viết Nhật/Hàn/Trung/Thái/Nga/Ả Rập… và từ vựng Pháp/Đức/Tây Ban Nha/Bồ Đào Nha/Ý/Indonesia/Anh/Việt), ánh xạ mã `bcp47For`/`googleTtsLang`, và `segments` tách cụm tiếng Anh trong câu tiếng Việt. |
| `VeloYtSolver` | Giải thử thách "sig" và "n" (cả trên `signatureCipher` lẫn `url` trực tiếp) bằng yt-dlp-ejs (`assets/ytsolver`) trên trình phát `tv-player-ias-tcl` 8 chữ số STS trong WebView ẩn (`fetch` bất đồng bộ + mã phản hồi 200 tường minh), lưu đệm `preprocessed_player` để các lần tải sau giải dưới 0,4 giây. |
| `VeloPageReader` | "Đọc to trang": thanh nổi trên trang (tạm dừng, tốc độ, Nữ Bắc / Nam Bắc / Google, dừng), đoạn văn từ `VeloReader.EXTRACT_JS` hoặc chữ hiển thị của trang. Dừng khi đổi tab/trang. Ẩn danh và trang nhạy cảm chỉ dùng giọng ngoại tuyến. |
| `VeloYoutubeExtractor` | Hỗ trợ cả Shorts dọc 720p/1080p. Thứ tự client: `VISIONOS` → `IOS_PRODUCER` → `VISIONOS` từ trang (`credentials:'omit'`) → `TVHTML5` (gửi từ phiên trang YouTube đang mở kèm `SAPISIDHASH` + `DATASYNC_ID` / `X-Goog-PageId`, dự phòng HTTPS thuần, giải `sig` + `n`) → dự phòng. Luồng tải trực tiếp tự nhận diện `#EXTM3U` ngụy trang để chuyển sang HLS và thử lại GET thẳng khi CDN chặn Range. |
| `VeloHlsDownloader` | Rendition âm thanh riêng (`selectBestVariantWithAudio`), `#EXT-X-BYTERANGE`, gỡ đầu "ảnh giả" trước byte đồng bộ TS (`tsSyncOffset`), remux sang MP4 bằng `MediaExtractor`/`MediaMuxer` (`TimeFolder` gộp mốc thời gian sau discontinuity), 403 thử lại không có `Origin`. Cookie lấy theo từng URL. |
| `VeloVideoBridge.downloadChoosing` | Danh sách luồng đã thấy trên trang (≤ 12, xoá khi đổi trang); nhiều luồng → hộp chọn, luồng đang phát đứng đầu. `.mpd` không bao giờ lưu như tệp video. |

- Test: `Velo118FeaturesTest`.

## Trình phát video toàn màn hình (1.1.9)

| Module | Vai trò |
|---|---|
| `FullscreenVideoLayer` | Lớp phủ trên custom view toàn màn hình của WebView. Chế độ "trình phát Velo" khi đọc được trạng thái video: mọi chạm thuộc về Velo (thanh trên/giữa/dưới trong `deck`, cử chỉ tua/sáng/âm lượng/chạm đôi/giữ 2×/chụm), thanh điều khiển gốc của trang được ẩn bằng CSS (`pageControlsJs`). Không đọc được trạng thái (WebView cũ không có script khung con) hoặc người dùng chọn điều khiển của trang → chế độ cử chỉ cũ, trang vẫn nhận chạm. |
| `FullscreenVideoLayer.Q_JS` / `commandJs` | Khung trên: `__veloFsQ()` trả `cur,dur,rate,w,h,paused,ended,buffering,bufferedEnd`; `__veloFsDo(cmd,arg)` (play/pause/toggle/seek/by/rate). Video trong iframe khác nguồn: gửi `postMessage({__veloFsCtl})` xuống khung, khung trả `{__veloFsSt}` lên `window.top`; khung trên chọn khung có video lớn/đang phát. Thăm dò 400 ms khi bộ điều khiển hiện, 1 s khi ẩn, dừng khi thoát. |
| `FS_FRAME_JS` | Phần khung con trong `VeloVideoScriptBuilder.buildContentScript` (chỉ `!IS_TOP`); chỉ nhận lệnh từ `window.parent`/`window.top`. |
| `SeekBarView` | Thanh tua vẽ tay: nền, phần đã tải, phần đã xem, núm phóng to khi kéo. |
| `fitScale` | Vừa / lấp đầy / kéo giãn bằng `setScaleX/Y` trên custom view (chạy với mọi trình phát, kể cả iframe); PiP luôn về tỉ lệ 1. |

- Khung con báo `claim` khi chính nó đang tua (`onFrameMedia` kind `claim` → `jsSeekClaimed`) để Velo không tua thêm bằng phím mũi tên.
- Test: `Velo119FeaturesTest`.

## Tương thích trang web và an toàn trợ lý (1.2.4)

| Module | Vai trò |
|---|---|
| `BrowserChromeClient.onCreateWindow` / `BrowserJumpGuard.resolvePendingPopup` | Cửa sổ `window.open()` nhận WebView của một `BrowserTab` chưa vào danh sách tab (`popupPending`), nhờ đó giữ `window.opener`. Địa chỉ thật đầu tiên đi qua `shouldAllowPopupWindow` như cũ: bị chặn thì `dropPendingPopup`, được phép thì tab vào danh sách và lên trước (`popupFresh` chặn lần tải lại thừa). Không điều hướng trong 20 giây thì giải phóng. `onCloseWindow` đóng tab do script mở. |
| `withAndroidPermissions` | Hỏi quyền Android (camera, micro, vị trí) rồi mới trả lời trang; một yêu cầu tại một thời điểm. Trang được hỏi riêng (`grantedMediaSites`, chỉ giữ trong bộ nhớ). |
| `showHttpAuthDialog` | HTTP Basic/Digest: tài khoản chỉ đưa cho WebView, không lưu; mọi lối thoát đều trả lời `HttpAuthHandler`. |
| `VeloDesktopMode.desktopUaFor` | UA máy tính theo phiên bản thật của WebView, khớp client hints. |
| `VeloXhrRelay.SHIM_JS` | Chỉ chuyển tiếp XHR khi trang không tự đặt `X-Requested-With` (WebView giữ nguyên giá trị trang đặt, chỉ thêm tên gói khi thiếu header). |
| `VeloAssistantActivity.confirmCall(…, auto)` | `auto` chỉ đúng khi người dùng đọc số hoặc tên khớp đúng (`VeloAssistantPhone.isSureMatch`); hành động `[[velo:call|…]]` của Gemini luôn `auto = false`. |
| `VeloAssistantPhone.sendSms(…, token)` | Mỗi phần tin nhắn có `PendingIntent` kết quả; `smsSentReceiver` (không xuất ra ngoài) gom đủ rồi mới báo đã gửi. |
| `VeloAssistantPhone.matchesRecipient` / `buildDirectChatUri` | So tên chính xác (bỏ dấu, không so tiền tố) để mở liên kết sâu hội thoại theo SĐT danh bạ (`whatsapp://`, `tg://`, `zalo.me`, `viber://`) mà không cần dịch vụ Trợ năng. |
| `VeloBookmarkBackup` | Xuất / đọc tệp dấu trang Netscape, hàm thuần; khi nhập chỉ nhận http(s), giới hạn 8 MB / 10.000 mục. |

- Test: `Velo124FeaturesTest`.

## Trang web khó vào: kiểm tra bot và nhà mạng chặn (1.2.8)

| Module | Vai trò |
|---|---|
| `VeloPageGuard` | Script của Velo (khung video, giữ `blob:`, relay X-Requested-With, mật khẩu, media, thanh cuộn…) không chạy trên trang kiểm tra bot: khung của `challenges.cloudflare.com`, hCaptcha, Arkose, DataDome, reCAPTCHA bị bỏ qua hẳn; trang "Just a moment…" của chính site được nhận ra khi script của nó gán `window._cf_chl_opt` → `PRELUDE_JS` (script document-start đầu tiên) trả các hàm gốc về như cũ và tắt Velo cho tài liệu đó. Trang thật mở sau khi qua kiểm tra là tài liệu mới, có đủ tính năng. Chặn quảng cáo (luật mạng + CSS) không đổi. |
| `VeloUnblock` | "Vượt chặn nhà mạng": trước khi tải tài liệu/iframe của tên miền mới, `precheck` xem DNS hệ thống có trả địa chỉ giả (127.0.0.1…) không; DoH xác nhận → tên miền đăng ký vào danh sách, `VeloWebViewCompat.setProxyOverride` (reverse bypass: chỉ các trang đó) trỏ tới proxy HTTP CONNECT trên 127.0.0.1 trong Velo, proxy nối tới IP từ DoH (ưu tiên Google), chia ClientHello TLS đầu tiên thành 3 bản ghi TLS cắt ngang SNI (mỗi bản ghi một gói TCP, `TCP_NODELAY`), rồi chỉ chuyển byte (TLS đầu-cuối). Có hai đường phát hiện: `precheck` khi DNS trả địa chỉ giả, và `routeAfterFailure` khi kết nối của trang thất bại mà DoH có IP công cộng. Hoạt động cả khi VPN DNS bảo mật đang chạy. `proxyFor` cho XHR relay dùng chung proxy. Danh sách lưu trong prefs `velo_unblock` (không ghi ở ẩn danh). Proxy từ chối mọi host không nằm trong danh sách. |
| `IncognitoSessionStore` | Tab ẩn danh đang mở (id, tiêu đề, địa chỉ, tab đang xem) lưu trong `noBackupFilesDir/velo_incog_session.bin`, mã hóa AES-256-GCM bằng khóa AndroidKeyStore. `wipe` xóa tệp và khóa khi người dùng đóng tab ẩn danh cuối cùng hoặc chọn “Đóng tất cả”. Khi phiên còn được giữ, `VeloIncognitoActivity` không xóa cookie lúc onCreate/onDestroy. |
| `VeloBlockCheck` | Trang không mở được (lỗi DNS/kết nối/chứng chỉ) khi DNS bảo mật đang tắt: tra tên miền bằng DNS của mạng và DNS‑over‑HTTPS (Cloudflare → Google). DNS của mạng không trả địa chỉ hoặc trả địa chỉ giả (0.0.0.0, 127.x, mạng nội bộ) mà DoH có địa chỉ thật → thanh "Nhà mạng đang chặn … · Mở bằng DNS bảo mật" (bật `VeloDnsVpnService`, tải lại trang). |

- Thêm script mới chạy trên trang: bọc bằng `VeloPageGuard.guard(js)`; nếu nó thay hàm có sẵn của trình duyệt (prototype, `window.fetch`…) thì đăng ký hàm trả lại bằng `VeloPageGuard.onCheckPage("function(){…}")`.
- Test: `Velo128Test`.

## Sửa gì ở đâu (bản đồ nhanh)

| Muốn sửa | Mở file |
|---|---|
| Vuốt thanh công cụ đổi tab / dải tab / đóng tab bằng vuốt | `ToolbarSwipeController`, `TabCarousel`, `TabStrip`; toán ngưỡng/thời gian ở `VeloMotionSpec` |
| Màn hình danh sách tab | `TabSwitcherView` (+ `closeTabAt`, `refreshTabSwitcherCards` trong `VeloBrowserActivity`) |
| Thanh địa chỉ, nút, bố cục thanh | `BrowserBars`, `BrowserBarColors`, `CapsuleBar`, `BarsAutoHider`, `PageTintController` |
| Chặn quảng cáo | `ShieldsEngine` (vào/ra), `ShieldsMatcher` (luật), `ShieldsScriptlets`, `assets/shields_rules.txt` |
| Chặn cửa sổ bật lên / nhảy trang / cú chạm bị cướp | `BrowserJumpGuard`, `BrowserPageClient`, `BrowserChromeClient`: `shouldAllowPopupWindow`, `shouldBlockAutoRedirectOrJump`, `isTapHijack`, `shouldOverrideUrlLoading`, `onCreateWindow` |
| Trang không vào được (Cloudflare, nhà mạng chặn) | `VeloUnblock`, `VeloPageGuard`, `VeloBlockCheck`, `VeloXhrRelay`, `VeloDnsVpnService` |
| Script chèn vào trang | `injectShieldsAndMediaScripts` → `injectPageScriptsNow` trong `BrowserPageScripts`; `VeloVideoScriptBuilder` (video), `PageInject` (chống gửi lặp) |
| Video toàn màn hình / PiP / tải video | `FullscreenVideoLayer`, `VeloVideoBridge`, `VeloHlsDownloader`, `VeloYoutubeExtractor` |
| Âm thanh Velo (XEQ: GEQ/PEQ, MBC 3 tầng, Limiter) | `VeloAudioDsp` (toán DSP & `DynamicsProcessing` 2 tầng), `VeloAudioDspSheet` (giao diện 4 thẻ) |
| Tải tệp | `PageDownloads`, `VeloFileDownloader`, `VeloParallelFetch`, `VeloFileType` |
| DNS bảo mật | `VeloDnsVpnService`, `DoHClient`, `SecureDnsConfig`, `VeloSecureDnsActivity` |
| Trợ lý / Gemini / giọng đọc | `VeloAssistant*`, `VeloGemini*`, `VeloSpeech`, `VeloGoogleTts` |
| Cài đặt | `VeloSettingsActivity` (+ `SettingsKit`), giá trị lưu ở `VeloConfig` |
| Hiệu ứng chuyển động | `VeloMotion` (Android), `VeloMotionSpec` (toán thuần, có test) |

## Quy tắc khi thêm tính năng

1. Tính năng mới là một lớp riêng với `Host` nhỏ; `VeloBrowserActivity` chỉ tạo và gọi nó.
2. Không tạo `new Thread` / thread pool riêng: dùng `VeloExecutors` (bộ test kiểm tra điều này).
3. Không đọc/ghi đĩa hay mạng trên luồng giao diện.
4. Phần tính toán thuần (không cần Android) để dạng hàm `static` và viết test JVM trong `app/test`.

## Trợ lý có kiểm chứng, vị trí, ô nhập không an toàn (1.3.4)

| Module | Vai trò |
|---|---|
| `VeloGemini.tier` / `modelChain` | Helium → Hydrogen → một mô hình nhanh. `usesThinkingLevel` nhận theo thế hệ (sau Gemini 2, trừ Flash-Lite), không theo một tên. `prepareBodyForModel` đổi `generationConfig` cho hợp mô hình; 400 vì mức suy nghĩ thì hỏi lại cùng mô hình với cấu hình trơn; 404 gọi `onModelGone` để bỏ khỏi danh sách đã lưu. |
| `VeloAssistant.thinkingFor` | Chọn `minimal` / `low` / `medium` / `high`. `minimal` chỉ cho lượt đầu của Helium vì lịch sử gửi đi không kèm chữ ký suy nghĩ. |
| `VeloAnswerCheck` | Thuần Java: gắn `[n]` theo `groundingSupports`, so số với dữ liệu đã đọc (cả hiệu, tổng, tích, phần trăm đơn giản), đánh dấu câu có số không nguồn. |
| `VeloAssistantWeb.mustHaveSource` | Câu hỏi về dữ liệu hay đổi: không đọc được nguồn thì không có lần hỏi dự phòng theo trí nhớ. |
| `VeloAssistantPlace` | Vị trí gần đúng một lần cho câu hỏi cần nơi chốn; làm tròn 2 chữ số thập phân; không lưu; tắt khi cửa sổ ẩn danh đang hiện. Maps grounding chỉ chạy với key có thanh toán, key miễn phí dùng kết quả tìm web quanh tên khu vực. |
| `VeloInsecureField` | Script cho trang `http://`: cảnh báo đỏ dưới ô mật khẩu / số thẻ khi có tiêu điểm. Chỉ khung chính của trang. |

- Test: `Velo134AssistantTest`.

## Tiến độ tải (1.3.5)

- `VeloDownloadNotifier.postResult`: kết quả là thông báo riêng (tag `velo_result`), thông báo tiến độ bị huỷ. Android bỏ bản cập nhật của một thông báo đang hiện khi app gửi quá 5 lần/giây.
- `TaskStatus.stage` + `notifyStage`: việc sau byte cuối (ghép, lưu) hiện tên việc, không hiện số.
- Một `ProgressGate` cho mỗi lượt tải (hình và tiếng dùng chung); `stop()` kết thúc mọi luồng còn lại.
- Mã lượt tải bắt đầu từ đồng hồ nên không trùng giữa hai lần chạy hoặc hai tiến trình.
- `VeloIncognitoDownloadsActivity` chạy trong `:incognito`, nơi giữ danh sách tải ẩn danh.

## Cuộn trang trên máy yếu (1.3.6)

- `MemoryGuard.normalLiveTabs`: số trang sống theo `MemoryInfo.totalMem` (2 / 3 / 4–6), không chỉ theo cỡ heap.
- `BrowserTabSleep.checkMemorySoon` → `MemoryGuard.pressureLevel` → `relieveMemory`: thay các cảnh báo `RUNNING_*` mà Android 14+ không gửi nữa. Đọc ngoài luồng giao diện, chỉ đóng trang khi người dùng không cuộn.
- `BarsAutoHider.hide()` không bao giờ đổi kích thước khung trang; chỉ `settle` làm việc đó khi trang đứng yên.
- `VeloWebViewCompat.canDarken`: Android 13+, hoặc Android 10–12 có `ALGORITHMIC_DARKENING`. Còn lại (Android 7–9, giao diện sáng) dùng bộ lọc CSS.
- Script video: `queueScan` / `collectVideos` chỉ đi qua phần mới thêm; quét cả trang ở lần đầu, khi có custom element, hoặc khi thêm hơn 80 nhánh.
- Test: `Velo136Test`.

## Đáy trang và thanh công cụ dưới (1.3.7)

- Khung trang luôn kéo dài xuống dưới thanh công cụ dưới, không co lại theo nội dung trang: co lại thì thanh có lúc không tự ẩn.
- `PageBottomFit` chạy trong trang: mục ở đáy (fixed, sticky, ô nhập dưới vùng cuộn) được nâng bằng CSS `translate` khi thanh hiện, hạ khi thanh ẩn; cuối vùng cuộn thêm khoảng đệm bằng chiều cao thanh.
- `L.safe`: không nâng phần tử có lớp `fixed` / `absolute` bên trong lấy kích thước từ ngoài nó. `translate` biến phần tử thành khung chứa của các lớp đó; khung gốc cao 0 px làm cả trang co về 0 (trắng tinh).
- Lúc khung đổi cỡ, trang tự nâng / hạ trong sự kiện `resize` (cùng khung hình) nên không nháy. Mục trang tự thêm sau được `MutationObserver` nhận ra.
- `hideWanted`: vuốt xuống trước khi khung sẵn sàng thì thanh ẩn ngay khi khung xong. `pageArrived`: trang mới được chỉnh khung ngay.
- Test: `Velo137Test`.

## Kính lỏng (1.3.7)

- Kính chỉ có ở kiểu Liquid (`VeloConfig.isLiquidLook`, mặc định tắt). `VeloGlass.on(ctx)` là công tắc duy nhất; `VeloGlass.pick` / `VeloTheme.lit` chọn kích thước, màu theo kiểu. Ở kiểu Mặc định `Backdrop` là màu phẳng, `Pane` là hình bo góc một màu, tranh không được nạp.
- `VeloSheet.flowing()` (bảng ba chấm): bảng phẳng, tranh và sóng chỉ trong nút, có `BarWaves` riêng dừng khi bảng đóng.
- `VeloGlass.room(view, …)` đặt tấm nền (`Backdrop`) sau một màn, bảng chọn hoặc thanh công cụ; `VeloGlass.pane(…)` là miếng kính. Miếng kính tự leo cây view để tìm nền và chỉ vẽ phần tranh nằm sau nó, bẻ cong ở viền (AGSL, Android 13+). Máy cũ hoặc canvas phần mềm: tranh phóng to, làm mờ.
- `VeloTheme.panel` / `ripple` đổi màu bề mặt của theme (surface, elevated, omnibox, accent) thành kính; màu khác giữ nguyên. Lớp phủ trên video vẫn dùng `rounded`.
- Trước mỗi khung hình nền chỉ vẽ lại miếng kính đã đổi chỗ, mỗi chỗ một lần. Kính không đọc nội dung trang web.
- Thanh công cụ: `Backdrop.plain` tô phẳng thanh đúng màu thanh trạng thái, tranh chỉ hiện trong nút và ô địa chỉ; `BrowserBarColors.barTone` nhuộm tranh đó theo màu trang.
- `BarWaves` làm tranh trong kính của thanh trôi và gợn sóng (`Backdrop.flow`, khoảng 30 hình/giây); nghỉ sau 20 giây không chạm, khi cuộn trang, khi Velo không ở trước hoặc khi tắt / giảm chuyển động.
- Liquid luôn sáng (1.4.2): `VeloTheme.isDark` là giao diện của Velo, `VeloTheme.isThemeDark` là chủ đề mà trang web theo; hộp thoại hệ thống dùng `VeloTheme.dialogTheme`. Tranh `velo_glass_dark` chỉ nằm trong nút thanh công cụ khi trang web có màu tối.
- Tranh nền: dựng 3D bằng Blender, `scripts/brand/render_glass_art.py`. Test: `Velo137GlassTest` (độ tương phản chữ ≥ 4,5).
