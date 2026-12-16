# Changelog

## v1.2.5 (2026-12-16)

**Thanh địa chỉ ẩn/hiện mượt hơn**
- Vuốt trang để ẩn/hiện thanh địa chỉ không còn giật lúc Magic Capsule hiện lên. Trước đây trang bị đổi kích thước giữa lúc đang cuộn nên phải dựng lại (khựng một nhịp, có lúc nảy lên xuống). Giờ trang chỉ được chỉnh kích thước khi đứng yên (vừa tải xong, chuyển tab, ngừng cuộn); lúc cuộn, thanh trên và thanh dưới chỉ trượt và mờ đi.
- Bố cục tách đôi: khi cuộn, thanh địa chỉ ở trên giữ nguyên, chỉ thanh công cụ dưới ẩn đi (Magic Capsule hiện ở dưới).
- Bố cục thanh ở trên: thanh địa chỉ trượt lên cùng trang (vẽ trên lớp riêng) thay vì chỉ mờ dần.
- Thanh dưới trượt hẳn xuống (trước đây có lúc nhảy lên để lộ một dải trắng rồi mới biến mất).
- Magic Capsule hiện lên cùng lúc thanh trượt đi (chậm hơn một nhịp ngắn) thay vì bật ra sau cùng.
- Vuốt ngược giữa chừng (ẩn rồi hiện lại ngay) chạy tiếp từ vị trí đang dở, không nhảy.
