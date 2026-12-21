# Đồng Hồ Cát APK (Kotlin + WebView + ForegroundService)

Dự án Android sẵn sàng build thành file APK bằng **GitHub Actions** (không cần cài Android Studio trên máy).

## Tính năng chính
- Giao diện đồng hồ cát giữ nguyên từ bản HTML (đếm ngược + % 5 số lẻ `0.00001%` → `100%`, Pomodoro, mốc giờ đích, màu cát đa sắc, ASMR tiếng cát, nhật ký ngày).
- **Thông báo đếm ngược trực tiếp trên điện thoại**: thanh tiến trình + `%` + đồng hồ đếm ngược chạy liên tục ở thanh thông báo, kèm nút **Tạm dừng / Tiếp tục / Lật lại / Tắt**.
- **Thêm file nhạc nền từ máy** (`.mp3`, `.wav`, `.m4a`, `.ogg`, `.flac`...): tự sao chép vào bộ nhớ riêng của app (không bị mất quyền sau khi tắt/mở máy), lặp vô hạn, chỉnh âm lượng, tùy chọn tự phát/dừng theo đồng hồ cát và chạy nền kể cả khi khóa màn hình.

## Cách build APK bằng GitHub Actions
1. Giải nén file `DongHoCatAPK.zip`, tạo repository mới trên GitHub và tải toàn bộ các file & thư mục (bao gồm `.github/workflows/build-apk.yml`) lên nhánh `main`.
2. Mở tab **Actions** trên repo GitHub -> chọn workflow **Build Dong Ho Cat APK** (nếu chưa tự chạy thì bấm **Run workflow**).
3. Chờ vài phút build xong -> tải artifact **DongHoCat-debug-apk** -> giải nén lấy `app-debug.apk` và cài lên điện thoại Android.
