# Changelog

## v1.3.4 (2026-12-19)

**Trợ lý Velo chính xác hơn**
- **Gemini Helium là mô hình chính,** Hydrogen chỉ còn là dự phòng. Mức suy nghĩ tự chỉnh theo câu hỏi: lệnh và trò chuyện ngắn thì nhanh, hỏi đáp thường ở mức vừa, tra cứu và phân tích ở mức cao. Mô hình đã bị gỡ được bỏ khỏi danh sách ngay.
- **Nguồn nằm đúng câu:** khi Gemini tra Google, số nguồn [1], [2] đặt ngay sau câu được nguồn đó chứng minh. Câu có số liệu mà không có nguồn mang dấu "chưa kiểm chứng".
- **Không trả lời số liệu theo trí nhớ:** giá vàng, tỷ giá, lãi suất, luật, thời tiết và tin tức phải có nguồn; không lấy được thì trợ lý nói thẳng.
- **Đối chiếu con số ngay trên máy:** số trong câu trả lời được so với dữ liệu vừa đọc, lệch thì có dòng cảnh báo.
- **Nút "Kiểm chứng lại"** dưới mỗi câu trả lời: tra nguồn và kiểm tra lại với mức suy nghĩ cao.
- **Đọc liên kết bạn dán** bằng công cụ đọc link của Gemini, kèm nội dung Velo tự đọc. Mọi câu hỏi đều kèm ngày giờ Việt Nam.
- **Vị trí, tắt sẵn:** bật "Cho trợ lý dùng vị trí" để hỏi thời tiết, quán ăn, cây xăng, ATM gần đây. Chỉ lấy vị trí gần đúng khi câu hỏi cần, làm tròn khoảng 1 km, không lưu, không dùng khi ẩn danh, và luôn báo dưới câu trả lời.
- Cài đặt › Trợ lý Gemini hiện mô hình vừa trả lời và thời gian phản hồi.

**An toàn**
- **Cảnh báo đỏ ngay tại ô nhập** khi bạn chạm vào ô mật khẩu hoặc số thẻ trên trang không mã hoá (http).

**Tiết kiệm pin và bộ nhớ**
- **Trang đang ẩn nhường bộ nhớ trước:** khi Velo ở nền và máy thiếu RAM, Android được thu hồi tiến trình hiển thị trang trước thay vì đóng cả ứng dụng. Tab đang phát nhạc, phát video hoặc đang đọc to vẫn giữ nguyên mức ưu tiên.
- **Không tải lại trang khi đang ở nền:** trang bị thu hồi chỉ được mở lại, kèm lịch sử quay lại / tiến tới (trừ tab ẩn danh), khi bạn quay về Velo.
- **Tab ngủ đúng giờ:** tab nền không dùng 30 phút được cho ngủ kể cả khi bạn chỉ ở yên một tab. Trước đây việc này chỉ chạy khi đổi tab hoặc rời ứng dụng. Thời gian nghỉ tính từ lúc nhạc hoặc video dừng.
- **Wi-Fi giữ chế độ tiết kiệm điện khi phát nhạc, video:** bỏ chế độ độ trễ thấp vốn chỉ cần cho trò chơi và gọi video.
- **Khóa giữ CPU khi phát nền rút từ 6 giờ xuống 10 phút,** tự gia hạn khi còn âm thanh thật. Trang báo sai trạng thái "đang phát" không còn giữ máy thức hàng giờ.

**Sửa lỗi**
- Sửa trường hợp trang mở sau khi mọi tab nền đã bị thu hồi có thể đứng hình vì bộ đếm thời gian của trang chưa được chạy lại.
- Tab đang được đọc to ở nền không còn bị cho ngủ giữa chừng.

**Mã nguồn**
- Bỏ mục "Thêm biểu tượng Velo ra màn hình chính" và hộp hỏi lúc mở lần đầu vì không còn cần.
- Tách màn hình trình duyệt từ một tệp hơn 9.300 dòng thành các lớp theo chủ đề: thanh công cụ, cử chỉ, menu, tải trang, chặn nhảy trang, dịch, hình trong hình, tab ngủ.
