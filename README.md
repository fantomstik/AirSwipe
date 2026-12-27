# AirSwipe — Cử Chỉ Không Chạm cho mọi ứng dụng Android

Điều khiển vuốt lên, xuống, trái, phải, nắm tay, xòe tay không chạm màn hình bằng camera trước + AI MediaPipe (chạy 100% offline), bật/tắt 1 chạm ngay trên thanh thông báo (Quick Settings).

## Cách build file APK bằng GitHub Actions
1. Giải nén file `AirSwipe_v1.0.zip` và đưa toàn bộ thư mục lên một repository GitHub mới (bao gồm thư mục ẩn `.github/workflows/build.yml`).
2. Vào tab **Actions** trên GitHub → chọn workflow **Build AirSwipe APK** → bấm **Run workflow** (hoặc tự động chạy sau khi push).
3. Chờ ~2–3 phút build xong, tải artifact **`AirSwipe-v1.0-debug-apk`** về điện thoại và cài đặt.
   *(Workflow tự động tải sẵn mô hình `hand_landmarker.task` nhúng thẳng vào APK).*

## Cách thiết lập trên điện thoại
1. Mở app **AirSwipe** → cấp **Quyền Camera**, bật **Quyền Trợ năng (Accessibility)** cho AirSwipe, và tắt giới hạn pin chạy nền.
2. Kéo thanh thông báo (Quick Settings) xuống → bấm biểu tượng chỉnh sửa ô → kéo ô **AirSwipe** lên trên cùng để bật/tắt nhanh bất kỳ lúc nào.
