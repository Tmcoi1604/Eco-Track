# Nhật ký thay đổi - nhánh `theanh`

Tài liệu này liệt kê những gì đã **sửa** và **bổ sung** trên nhánh `theanh` so với `main`
(commit gốc `c81b7b4`). Công việc chia làm 3 giai đoạn, mỗi giai đoạn một commit:

| Giai đoạn | Commit | Nội dung chính |
|---|---|---|
| 1 | `a23c2b4` | Sửa nền: batch, nguồn vị trí, ngưỡng pin, gửi lại hàng đợi, lỗi giao diện |
| 2 | `dce7e59` | Đo năng lượng theo phiên, màn hình Kết quả đo, xuất CSV, server lưu SQLite |
| 3 | `761a6f3` | Fused Location, thích ứng chuyển động, nén gzip |
| 4 | (commit này) | Thiết kế lại giao diện: 3 tab, thanh điều hướng giọt nước |

Tổng cộng: 17 file, +2174 / −353 dòng. 7 file mới.

---

## 1. Các lỗi đã sửa

| # | Vấn đề trong bản gốc | Ảnh hưởng | Cách sửa |
|---|---|---|---|
| 1 | Batch không có tác dụng: có từ 1 mẫu trở lên là gửi ngay, kích thước batch (25/10 mẫu) chỉ là giới hạn trên | Chế độ Tiết kiệm thực tế gửi 1 mẫu/request, không giảm số lần bật radio mạng, đi ngược mục tiêu đề tài | Chỉ gửi khi hàng đợi **đủ batch** hoặc khi mẫu cũ nhất đã chờ quá **độ trễ tối đa** (Tiết kiệm 5 phút, Cân bằng 2 phút, Chi tiết gửi ngay) |
| 2 | Bật **song song** GPS và network provider | Tốn gần gấp đôi năng lượng định vị | Mỗi chế độ chỉ dùng một nguồn: Tiết kiệm dùng mạng, Cân bằng và Chi tiết dùng GPS; nguồn mạng không trả vị trí thì tự chuyển sang GPS |
| 3 | Pin ≤ 15%: vẫn bật GPS nhưng bỏ hết mẫu nhận được (`isPaused`) | Tốn pin vô ích, mâu thuẫn với README | Chuyển sang nguồn mạng, 60 giây / 150 m, batch 50, vẫn ghi dữ liệu |
| 4 | Đăng ký lại GPS mỗi lần hệ thống gửi `ACTION_BATTERY_CHANGED` (rất thường xuyên) | Bật/tắt bộ định vị liên tục | Chỉ đăng ký lại khi cấu hình thực sự đổi (ngưỡng pin, chế độ, nguồn) |
| 5 | Chỉ gửi hàng đợi khi có vị trí mới | Mất mạng rồi đứng yên thì dữ liệu kẹt mãi trong SQLite | Hẹn giờ gửi đúng lúc hết độ trễ tối đa + WorkManager gửi lại khi có mạng |
| 6 | Server sập thì thử gửi lại sau **mỗi** vị trí (mỗi lần chờ timeout 8 giây) | Bật radio liên tục, chặn luồng gửi | Sau một lần lỗi nghỉ 60 giây, giao cho WorkManager (backoff luỹ thừa từ 30 giây) |
| 7 | Dừng theo dõi khi còn mẫu trong hàng đợi | Mẫu nằm lại, không được gửi | WorkManager gửi nốt phần còn lại sau khi dừng |
| 8 | Mỗi lần gửi tạo một `thread {}` mới | Có thể gửi trùng một batch | Một luồng gửi duy nhất (single-thread executor) + khoá trong `LocationUploader` |
| 9 | Tiêu đề trạng thái kẹt ở "Đang chờ tín hiệu vị trí" dù đã có vị trí | Giao diện báo sai | Cập nhật thành "Đang theo dõi · <nguồn>" khi có vị trí đầu tiên |
| 10 | Mở lại app khi service đang chạy: nút hiện "Bắt đầu", tiêu đề "Đang dừng" | Người dùng không biết app đang chạy | Lưu trạng thái vào SharedPreferences, khôi phục khi mở lại |
| 11 | % pin chỉ cập nhật một lần lúc mở app | Số liệu pin trên màn hình bị cũ | Lắng nghe thay đổi pin liên tục |
| 12 | Số batch đã gửi về 0 khi service khởi động lại | Thống kê sai | Lưu số đếm vào SharedPreferences, tính theo phiên |
| 13 | `onUpgrade` của SQLite xoá bảng `locations` | Nâng cấp app làm mất dữ liệu chưa gửi | Migration giữ dữ liệu (v1 → v2 → v3) |
| 14 | README ghi đường dẫn `F:\TUPMDD` và yêu cầu JDK 27 | Người khác không làm theo được | Sửa đường dẫn chung; JDK 17+ để chạy wrapper, Gradle tự tải JDK 25 |

Các lỗi phát hiện và sửa trong quá trình làm:

- Fused Location giao vị trí trễ (do gom ở phần cứng), nên `captured_at` nếu lấy theo lúc nhận
  callback sẽ sai. Đã chuyển sang dùng `location.time`, tức lúc đo thật.
- Phiên ghi trước khi có gzip hiện "nén 0.0×"; giờ hiện "--".
- Fused Location ở mức Cân bằng/Tiết kiệm không giao vị trí: Google Play Services nhận vị trí nhưng giữ
  mãi trong bộ gom (`setMaxUpdateDelayMillis`). Đã xác nhận bằng thí nghiệm trên emulator (gom: hơn 2
  phút không có callback; không gom: callback sau 0,3 giây; gọi `flushLocations()`: 5 vị trí bị giữ được
  giao ngay). Sửa bằng bộ canh ép giao khi quá hạn gom, tự tắt gom nếu vẫn kẹt, tắt
  `waitForAccurateLocation`, và cộng thời gian gom vào hạn chờ trước khi nâng mức chính xác. Sau khi sửa,
  mẫu Fused · Cân bằng đến máy chủ trong vòng 2 phút.

---

## 2. Tính năng bổ sung

### 2.1. Giai đoạn 1: cấu trúc lại luồng theo dõi

- **`TrackingPolicy`**: một chỗ duy nhất tính cấu hình (nguồn, chu kỳ, khoảng cách, batch, độ trễ tối
  đa) từ chế độ và mức pin.
- **`LocationUploader`**: gửi hàng đợi theo batch, dùng chung cho service và WorkManager.
- **`UploadWorker`** (WorkManager): gửi lại khi có mạng, tồn tại cả khi service đã dừng.
- Đổi chế độ ngay khi đang theo dõi, không cần dừng.
- Màn hình chính hiện nguồn vị trí, kích thước batch và tiến độ gom batch (ví dụ "Đang gom batch: 6/10 mẫu").

### 2.2. Giai đoạn 2: đo năng lượng

- **Phiên đo**: mỗi lần bắt đầu theo dõi là một phiên; mỗi phiên chỉ có một cấu hình.
- **`SessionRecorder`** ghi cho mỗi phiên:

  | Nhóm | Chỉ số |
  |---|---|
  | Năng lượng | % pin đầu/cuối, %/giờ, điện lượng tiêu thụ (mAh, từ `CHARGE_COUNTER`), mAh/giờ |
  | Định vị | Số lần lấy vị trí theo nguồn, sai số trung bình, thời gian bật GPS/mạng |
  | Truyền dữ liệu | Request thành công/lỗi, request/giờ, byte đã gửi, mẫu/request, độ trễ trung bình |

- **Màn hình "Kết quả đo năng lượng"** (`ResultsActivity`): bảng so sánh theo cấu hình (chuẩn hoá theo
  giờ), chi tiết từng phiên, nút **Xuất CSV** (chia sẻ qua FileProvider), nút **Xoá kết quả**.
- Mỗi mẫu gửi lên kèm `sessionId`, `mode`, `provider`; header `X-Device-Id` phân biệt điện thoại.
- **Server** (`server.py`):
  - Lưu vào SQLite `eco_track_server.db`, tắt server không mất dữ liệu; `--reset` để xoá.
  - Dashboard thêm thống kê byte, mẫu/batch và bảng **Các phiên đo**.
  - Xuất `GET /api/export/sessions.csv` và `GET /api/export/samples.csv`.
- README: giải thích chỉ số, lưu ý emulator, quy trình thí nghiệm với `dumpsys batterystats` và
  Battery Historian.

### 2.3. Giai đoạn 3: tối ưu nâng cao

- **Fused Location** (`LocationEngine.kt`): công tắc chọn giữa `PlatformEngine` (LocationManager) và
  `FusedEngine` (Google Play Services).
  - Mức ưu tiên: Tiết kiệm → `LOW_POWER`, Cân bằng → `BALANCED_POWER_ACCURACY`, Chi tiết → `HIGH_ACCURACY`.
  - `setMaxUpdateDelayMillis` cho phép hệ thống gom vị trí ở phần cứng rồi giao một lần.
  - Nguồn rẻ không trả vị trí thì tự nâng lên chính xác cao; máy không có Play Services thì khoá công tắc.
- **Thích ứng chuyển động**: công tắc bật/tắt.
  - Đứng yên 3 phút trong bán kính 50 m → lấy mẫu 5 phút/lần bằng nguồn rẻ nhất.
  - Quay lại bình thường khi cảm biến `TYPE_SIGNIFICANT_MOTION` kích hoạt hoặc vị trí định kỳ cho thấy
    đã di chuyển.
  - Chế độ Chi tiết luôn tắt để làm mốc so sánh.
- **Nén gzip**: batch JSON được nén (`Content-Encoding: gzip`), server tự giải nén; ghi byte trước/sau nén.
- Phiên đo theo **cấu hình** = chế độ + nguồn vị trí + thích ứng; đổi bất kỳ mục nào sẽ mở phiên mới.
- Chỉ số thêm: số vị trí từ Fused, thời gian bật Fused, thời gian đứng yên, số lần được đánh thức,
  tỉ lệ nén. CSV và dashboard server có cột tương ứng.

### 2.4. Giai đoạn 4: thiết kế lại giao diện

Thiết kế trên Claude Design (canvas "Eco Track - Thiết kế giao diện mới"), phong cách "calm utility":
nền sáng trung tính, thẻ trắng bo góc 20–24dp, một màu nhấn xanh lá `#0E7C5A`, icon dạng nét.

- **Một activity, 3 tab**: Theo dõi / Kết quả / Cài đặt (bỏ `ResultsActivity` riêng).
- **Thanh điều hướng giọt nước** (`LiquidBottomBar`, custom view): chỗ lõm dưới tab đang chọn, giọt
  nước màu nhấn nằm trong chỗ lõm; khi chuyển tab, giọt nước bay theo vòng cung (0,45 giây, đường cong
  sine), chỗ lõm cũ thu lên và chỗ lõm mới trũng xuống có nảy nhẹ. Tôn trọng tỉ lệ hoạt ảnh của hệ thống.
- **Tab Theo dõi**: chip trạng thái (đang theo dõi / đang chờ tín hiệu / đứng yên / đã dừng), toạ độ lớn
  kèm sai số và "N giây trước", thanh tiến độ gom batch, 3 ô số liệu, nút gạt chọn chế độ, nút
  Bắt đầu (xanh) / Dừng (đen).
- **Tab Kết quả**: biểu đồ thanh "Số lần gửi mỗi giờ" theo cấu hình, thẻ cấu hình gửi ít nhất, danh sách
  phiên gần đây (bấm để xem chi tiết trong hộp thoại).
- **Tab Cài đặt**: URL máy chủ (tự lưu khi gõ) kèm trạng thái gửi, hai công tắc thí nghiệm (chạm cả hàng
  để bật/tắt), xuất CSV, xoá kết quả, bảng ngưỡng pin.
- Vẽ tràn viền (edge-to-edge) có xử lý inset thanh trạng thái/điều hướng, sẵn sàng cho Android 15.
- Service lưu toạ độ cuối dạng có cấu trúc (vĩ độ, kinh độ, sai số, thời điểm) và độ trễ gửi tối đa để
  giao diện tự định dạng.

---

## 3. Danh sách file

### File mới

| File | Vai trò |
|---|---|
| `TrackingPolicy.kt` | Tính cấu hình theo dõi từ chế độ và mức pin |
| `LocationUploader.kt` | Gửi hàng đợi theo batch, nén gzip, ghi số liệu gửi |
| `UploadWorker.kt` | WorkManager gửi lại khi có mạng |
| `SessionRecorder.kt` | Ghi số liệu phiên đo, tính chỉ số, tạo CSV |
| ~~`ResultsActivity.kt` + `activity_results.xml`~~ | Màn hình Kết quả đo (Giai đoạn 2; gộp vào tab Kết quả ở Giai đoạn 4) |
| `LocationEngine.kt` | Platform và Fused Location |
| `res/xml/file_paths.xml` | Cấu hình FileProvider để xuất CSV |
| `LiquidBottomBar.kt` | Thanh điều hướng giọt nước (Giai đoạn 4) |
| `ResultsScreen.kt` | Tab Kết quả (thay `ResultsActivity`, Giai đoạn 4) |
| `screen_track.xml`, `screen_results.xml`, `screen_settings.xml`, `item_*.xml` | Layout 3 tab (Giai đoạn 4) |
| `values/colors.xml`, `drawable/bg_*`, `drawable/ic_*` | Bảng màu, nền thẻ, icon vector (Giai đoạn 4) |

### File sửa

| File | Thay đổi |
|---|---|
| `TrackingService.kt` | Viết lại: dùng policy/engine, gom batch thật, hẹn giờ gửi, ngưỡng pin, phiên đo, thích ứng chuyển động |
| `MainActivity.kt` + `activity_main.xml` | Khôi phục trạng thái, pin cập nhật liên tục, công tắc Fused/Thích ứng, nút Kết quả đo |
| `LocationDatabase.kt` | Singleton, bảng `sessions`, cột `session_id`/`provider`, migration v1→v3 không mất dữ liệu |
| `AndroidManifest.xml` | Khai báo `ResultsActivity` và FileProvider |
| `app/build.gradle.kts` | Thêm `work-runtime-ktx` và `play-services-location` |
| `server.py` | SQLite, giải nén gzip, thống kê theo phiên, xuất CSV |
| `README.md` | Cập nhật toàn bộ theo luồng mới, quy trình thí nghiệm |
| `.gitignore` | Bỏ qua `eco_track_server.db` |

---

## 4. Kiểm thử đã làm

Toàn bộ trên Android Emulator (Pixel 6, API 34) và server chạy cục bộ:

| Kịch bản | Kết quả |
|---|---|
| Cân bằng: gom batch, đứng yên vẫn gửi đúng hạn | Gửi 8 mẫu khi hết 2 phút; 4 mẫu còn lại tự gửi khi đứng yên |
| Pin 18% / 14% (giả lập) | Batch tăng lên 50; ở 14% chuyển sang nguồn mạng 60 giây, GPS tắt hẳn |
| Tắt server | Chỉ thử gửi 1 lần rồi nghỉ; bật lại server thì WorkManager gửi đủ 8 mẫu |
| Tiết kiệm trên emulator (không có vị trí từ mạng) | Sau 60 giây tự chuyển sang GPS |
| Mở lại app khi đang theo dõi | Nút và tiêu đề hiển thị đúng trạng thái |
| Hai phiên Chi tiết → Cân bằng | Chi tiết 6 request × 1 mẫu; Cân bằng 1 request × 4 mẫu; số liệu app và server khớp |
| Migration DB v1 → v2 → v3 | Không lỗi, dữ liệu phiên cũ còn nguyên |
| Fused + Cân bằng + thích ứng | Fused gom 4 vị trí giao một lần; đứng yên ~3 phút chuyển sang 5 phút/lần; di chuyển thì quay lại |
| Nén gzip | Batch 7 mẫu: 1369 → 356 byte (~3,8×); batch 1 mẫu ~1,1× |

### Chưa kiểm chứng

- **Số liệu năng lượng thật (mAh, %/h)**: emulator có bộ đếm điện lượng cố định, cần đo trên điện thoại
  thật theo quy trình trong README mục 3.3.
- **Cảm biến significant motion**: emulator không có, chỉ mới kiểm tra đường thoát đứng yên bằng vị trí định kỳ.
- **Nguồn mạng (Wi-Fi/cell) và Fused mức tiết kiệm/cân bằng**: emulator không giả lập được, cần điện thoại thật.
