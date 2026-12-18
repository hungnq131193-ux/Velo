# Changelog

## v1.3.1 (2026-12-18)

**Đăng nhập Google trên AdMob và các trang quản trị quảng cáo / nhà xuất bản**
- Sửa lỗi bấm “Đăng nhập” / “Đăng ký” trên `admob.google.com` và các trang quản trị quảng cáo, bán hàng tương tự (`apps.admob.com`, Zalo Ads, Lazada/Tiki Ads, Admicro, Eclick...) không mở được hoặc bị trắng trang do quy tắc chặn tên miền quảng cáo hiểu nhầm tab mới và tài nguyên chính chủ của trang là cửa sổ bật lên / mã nhúng bên thứ ba (quảng cáo nhúng trên trang khác và cửa sổ quảng cáo thật vẫn bị chặn như cũ).
- Giữ nguyên vẹn môi trường gốc của trang đăng nhập Google / Apple / Microsoft (không can thiệp các hàm DOM của trang, đồng bộ thông tin trình duyệt cả khi bật chế độ máy tính), cho phép trang đăng nhập chuyển hướng mượt về lại trang đích sau khi xác thực hoặc xác minh 2 bước, và giữ đúng địa chỉ quay về khi bàn giao sang màn hình đăng nhập tương thích của Velo.

**Thanh công cụ một dòng: đưa nút `+` mở tab mới trở lại**
- Nút **`+`** (đĩa mờ đồng bộ màu trang) trở lại ngay cạnh ô số tab trên thanh một dòng (ở dưới và ở trên): chạm 1 lần mở tab mới tức thì, nhấn giữ hoặc nhấn‑rê‑thả mở menu nhanh (Tab mới, Tab ẩn danh, Mở liên kết đã chép); tự đảo chiều tương ứng khi bật chế độ tay trái.

**Sửa lỗi tự bật chế độ dịch trang**
- Mở hoặc tải trang mới không còn tự bật thanh dịch: danh sách tự dịch lưu nhầm từ các bản cũ (khi thẻ menu chưa tách riêng nút dịch một lần) được dọn sạch; chế độ “Luôn dịch” giờ chỉ bật cho những trang bạn chủ động nhấn giữ nút **Dịch** trong menu `⋮`.
- Dịch một trang giờ chỉ áp dụng cho đúng trang đang xem: sang trang khác, tải lại trang hoặc về Trang chủ sẽ tự trở về chế độ gốc, không còn kéo trạng thái dịch sang các trang mở tiếp theo trong cùng tab.
- Ngay cả khi đã bật “Luôn dịch” cho một tên miền, Velo kiểm tra ngôn ngữ thật của nội dung trang sau khi tải xong: trang đã ở tiếng Việt (hoặc trùng ngôn ngữ đích) và trang khung đăng nhập ít chữ sẽ không bị bật thanh dịch.
- Sau khi bấm “Bản gốc” trên trang đang bật “Luôn dịch”, chạm nút **Luôn dịch** đang sáng trong menu `⋮` sẽ tắt hẳn tự dịch cho tên miền đó; mục “Quyền trang và dữ liệu biểu mẫu” trong Xoá dữ liệu duyệt web cũng xoá luôn các tuỳ chọn nhớ riêng theo trang.

**Hiệu năng nhanh hơn và giảm tải pin**
- Sửa lỗi nghẽn luồng mạng trong bộ vượt chặn nhà mạng khi một trang tải đồng thời nhiều tên miền phụ/CDN (trước đây các luồng kiểm tra DNS có thể tự chờ nhau tới 2,5 giây), đồng thời gộp các yêu cầu kiểm tra trùng tên miền.
- Nhẹ hơn trên mỗi trang web: bỏ quét lại cây DOM mỗi 4 giây trên các trang chỉ cập nhật chữ/bình luận; bộ đếm lưu vị trí “Xem tiếp” (15 giây/lần) chỉ chạy khi thực sự có âm thanh/video đang phát và tự tắt ngay khi tạm dừng.
- Giảm chi phí cầu nối WebView khi tải tài nguyên trang (bỏ đọc bảng header JNI cho ảnh, phông chữ, CSS, JS tĩnh) và bỏ kiểm tra cookie đồng bộ trên luồng giao diện ở mỗi lần tải trang xong.
- Tiết kiệm pin khi để máy nghỉ hoặc chạy nền: tạm dừng phát nhạc nền sẽ nhả ngay bộ xử lý âm thanh hệ thống (DSP) và bộ đếm theo dõi âm lượng; đồng hồ kim trên Trang tab mới dừng hẹn giờ khi ẩn hoặc vào nền; hiệu ứng nền động và cảm biến nghiêng tự nghỉ sau 20 giây không chạm (màn hình LTPO hạ nhịp làm tươi về mức nghỉ) và thức dậy tức thì ngay khi chạm hoặc cuộn; quay lại ứng dụng không còn đánh thức các tab nền đang ngủ khi chưa dùng cửa sổ nổi (PiP).
