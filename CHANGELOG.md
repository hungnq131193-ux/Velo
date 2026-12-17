# Changelog

## v1.2.9 (2026-12-17)

**Tab mới**
- Bấm nút “+” giờ mở ngay một tab mới (trang chủ Velo), không còn tự bật ô nhập địa chỉ và bàn phím. Muốn gõ địa chỉ thì chạm vào ô tìm kiếm như bình thường.

**Từ ẩn danh về tab thường**
- Trang tab mới ẩn danh có nút “Về tab thường”.
- Nhấn giữ nút “+” hoặc nút đếm tab khi đang ẩn danh có mục “Về tab thường”; trong menu ⋮, ô “Tab mới” đổi thành “Tab thường”.
- Nút Back ở trang đầu của tab ẩn danh đưa bạn về tab thường thay vì thoát app.
- Các tab ẩn danh vẫn được giữ lại, mở ẩn danh lần sau là thấy lại; chúng chỉ mất khi bạn đóng tab ẩn danh cuối cùng hoặc chọn “Đóng tất cả”.

**Bấm play video không còn bị nhảy trang**
- Nguyên nhân: script quảng cáo “tab-under” trên các trang phim bắt cú chạm ngay khi ngón tay chạm vào nút play, mở một tab mới với chính trang đang xem (cùng trang nên Velo cho qua và chuyển sang tab đó), rồi 15 ms sau đẩy tab gốc sang trang quảng cáo. Có trang còn mở “/pop?url=…” của chính nó rồi chuyển tiếp ra ngoài. Script này giữ sẵn hàm mở cửa sổ gốc ngay khi trang tải, nên lớp chặn tiêm sau của Velo không theo kịp.
- Giờ lớp chặn của Velo chạy trước mọi script của trang. Trong 10 giây sau khi bạn chạm vào trình phát: trang không mở được cửa sổ hay tab nào (kể cả bản sao cùng trang), không bấm hộ liên kết mở tab mới hoặc sang trang khác, không gửi form ra ngoài; tab gốc không bị đẩy sang trang khác, kể cả qua liên kết trung gian rồi máy chủ chuyển tiếp hay gửi form POST.
- Script quảng cáo không nuốt được cú chạm play nữa: video chạy ngay lần chạm đầu. Lớp quảng cáo trong suốt phủ lên trình phát bị gỡ ngay dưới ngón tay. Nhận ra cả khung ảnh bìa trước khi trình phát hiện ra.
- Bộ lọc thêm quy tắc chặn script pop-under tải từ tên miền đổi liên tục và cửa sổ “/pop?url=”; cửa sổ cùng trang cũng được hỏi bộ lọc.
- Bấm vào một liên kết thật vẫn mở bình thường; bị chặn nhầm thì có nút “Vẫn mở”/“Mở”. Áp dụng khi bật “Chặn trang tự chuyển hướng” hoặc “Chặn cửa sổ bật lên”. Các trường hợp khác giữ như bản 1.2.8.
- Lá chắn › “Nhật ký chuyển trang”: nếu một trang vẫn tự nhảy, chạm để gửi các lần chuyển trang / cửa sổ gần đây (chỉ lưu tạm trong bộ nhớ).
