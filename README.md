# Eco Track - Tối ưu điện năng cho ứng dụng định vị và truyền dữ liệu liên tục

## 1. Đề tài nghiên cứu

**Tối ưu điện năng tiêu thụ cho ứng dụng di động định vị và truyền dữ liệu liên tục**

Eco Track là ứng dụng Android mô phỏng một hệ thống theo dõi vị trí liên tục với mục tiêu giảm tiêu thụ pin mà vẫn duy trì mức độ chính xác và độ trễ truyền dữ liệu phù hợp. Ứng dụng ghi mẫu GPS/Wifi/cell, gom dữ liệu thành batch và gửi lên máy chủ HTTP. Khi không có mạng, mẫu vị trí được giữ trong SQLite để truyền lại sau.

## 2. Mô tả các phương án tối ưu

| Phương án | Nguồn vị trí | Chu kỳ | Khoảng cách tối thiểu | Batch | Độ trễ gửi tối đa | Mục tiêu |
|---|---|---:|---:|---:|---:|---|
| Tiết kiệm | Mạng (Wi-Fi/cell), dự phòng GPS | 30 giây | 50 m | 25 mẫu | 5 phút | Giảm bật GPS và số lần truyền mạng |
| Cân bằng | GPS, dự phòng mạng | 15 giây | 25 m | 10 mẫu | 2 phút | Cân bằng độ chính xác và năng lượng |
| Chi tiết | GPS, dự phòng mạng | 5 giây | 5 m | 1 mẫu | gửi ngay | Baseline: ưu tiên độ chính xác |

Ngưỡng pin (áp dụng cho mọi chế độ):

| Mức pin | Thay đổi |
|---|---|
| ≤ 20% | Batch tăng lên 50 mẫu, độ trễ gửi tối đa tăng gấp đôi (tối thiểu 5 phút) |
| ≤ 15% | Chuyển sang nguồn mạng, chu kỳ 60 giây, khoảng cách 150 m, batch 50, độ trễ 10 phút |

Các cơ chế tối ưu:

- **Một nguồn vị trí cho mỗi chế độ**: không bật song song GPS và network provider. Nếu nguồn mạng
  không trả vị trí trong `max(60 giây, 2 × chu kỳ)` thì app tự chuyển sang GPS cho tới hết phiên.
- **Gom batch thật sự**: chỉ gửi khi hàng đợi đủ số mẫu của batch, HOẶC khi mẫu cũ nhất đã chờ quá
  độ trễ tối đa. Nhờ đó radio mạng được bật ít lần hơn.
- **Hẹn giờ theo độ trễ**: khi điện thoại đứng yên và không có vị trí mới, app vẫn tự gửi phần còn lại
  đúng lúc hết độ trễ tối đa.
- **Không thử lại liên tục khi lỗi**: sau mỗi lần gửi thất bại, service chờ 1 → 2 → 4 → 8 → tối đa
  15 phút mới tự thử lại, đồng thời giao việc gửi lại cho WorkManager (chờ có mạng, backoff luỹ thừa
  từ 30 giây). Lỗi cấu hình (URL trống/sai, máy chủ trả 4xx) thì không tự thử lại mà chờ người dùng
  sửa URL; sửa xong khoảng 3 giây app gửi lại.
- **Dừng không mất dữ liệu**: khi dừng theo dõi, phần còn lại trong hàng đợi được WorkManager gửi nốt.
- **Chỉ đăng ký lại vị trí khi cần**: sự kiện pin đến rất thường xuyên, app chỉ đăng ký lại khi ngưỡng
  pin, chế độ hoặc nguồn vị trí thực sự đổi. Có thể đổi chế độ ngay khi đang theo dõi.
- **Gửi theo trạng thái mạng và sạc**: không có mạng thì không thử gửi (chờ mạng trở lại qua
  `NetworkCallback` và WorkManager); đang cắm sạc thì gửi ngay, không cần gom. App ghi số lần gửi qua
  Wi-Fi và qua mạng di động của từng phiên (radio di động tốn thêm "đuôi" năng lượng sau mỗi lần gửi).
- **Doze**: khi màn hình tắt lâu, `Handler` trong service không chạy. App đặt thêm alarm
  `setAndAllowWhileIdle` (không cần quyền exact alarm) đúng hạn gửi; `FlushReceiver` gửi phần còn lại.
  Trong lúc gửi, service giữ partial wakelock tối đa 30 giây để CPU không ngủ giữa chừng request.
  Đã thử `adb shell dumpsys deviceidle force-idle` trên điện thoại thật: mẫu vẫn gửi đúng hạn.
- SQLite lưu hàng đợi khi mất mạng hoặc máy chủ chưa sẵn sàng.
- Dịch vụ foreground duy trì theo dõi; thông báo có nút Dừng.
- Gửi dữ liệu trên một luồng nền riêng (single-thread executor) để không chặn giao diện và không gửi trùng.

### 2.1. Các biến thí nghiệm nâng cao (Giai đoạn 3)

Trên màn hình chính có hai công tắc. Cùng với chế độ, chúng tạo thành **cấu hình thí nghiệm** của
một phiên đo; đổi bất kỳ mục nào khi đang theo dõi sẽ mở phiên đo mới.

**1. Nguồn vị trí: Platform ↔ Fused Location**

| | Platform (`LocationManager`) | Fused (`FusedLocationProviderClient`) |
|---|---|---|
| Ai chọn nguồn | App chọn GPS hoặc network provider | Google Play Services tự phối hợp GPS/Wi-Fi/cell/cảm biến |
| Tiết kiệm | network provider | `PRIORITY_LOW_POWER` |
| Cân bằng | GPS | `PRIORITY_BALANCED_POWER_ACCURACY` |
| Chi tiết | GPS | `PRIORITY_HIGH_ACCURACY` |
| Gom vị trí | Không | `setMaxUpdateDelayMillis` = ½ độ trễ gửi tối đa: hệ thống gom vị trí ở phần cứng rồi giao một lần, CPU thức ít lần hơn |

Một số bản Google Play Services nhận vị trí nhưng giữ mãi trong bộ gom, không giao cho app. App có bộ
canh: đến hạn gom (độ trễ tối đa + 15 giây) mà chưa nhận vị trí nào thì gọi `flushLocations()` để ép
giao; nếu ép rồi mà vẫn kẹt trong khi Fused đã có vị trí mới thì tắt gom cho tới hết phiên. Máy gom
đúng sẽ tự giao trước hạn nên không bị ảnh hưởng.

Nếu nguồn rẻ không trả vị trí trong `max(60 giây, 2 × chu kỳ)` (với Fused cộng thêm thời gian gom), app nâng lên nguồn chính xác hơn
(Platform: GPS, Fused: `HIGH_ACCURACY`) cho tới hết phiên. Máy không có Google Play Services thì
công tắc Fused bị khoá và app dùng Platform.

**2. Thích ứng chuyển động**

- Nếu vị trí không ra khỏi bán kính 50 m (hoặc bán kính sai số, nếu lớn hơn) trong **3 phút**, app
  chuyển sang trạng thái **đứng yên**: nguồn rẻ nhất, mỗi **5 phút** một lần, không gửi thêm gì khác.
- App quay về cấu hình bình thường khi:
  - cảm biến `TYPE_SIGNIFICANT_MOTION` kích hoạt (cảm biến phần cứng rất tiết kiệm, nếu máy có), hoặc
  - vị trí "nhịp tim" 5 phút cho thấy đã di chuyển ra khỏi bán kính.
- Vị trí "nhịp tim" vẫn nằm trong bán kính chỉ dùng để phát hiện di chuyển: được tính là một lần lấy
  vị trí nhưng **không** xếp hàng gửi, nên khi đứng yên không bật radio để gửi lại cùng một chỗ.
- Chế độ **Chi tiết** luôn tắt thích ứng để làm mốc so sánh.
- Thời điểm ghi nhận của mẫu dùng `location.time` (lúc đo), nên vị trí do Fused giao trễ vẫn tính
  đúng độ trễ và thời gian đứng yên.

**3. Chế độ demo** (Cài đặt → Chế độ demo): chỉ rút ngắn các mốc thời gian để trình diễn trong vài
phút; nguồn vị trí, chu kỳ, khoảng cách, kích thước batch giữ nguyên.

| Mốc thời gian | Thật | Demo |
|---|---:|---:|
| Không ra khỏi bán kính thì coi là đứng yên | 3 phút | 20 giây |
| Nhịp tim khi đứng yên | 5 phút | 30 giây |
| Độ trễ gửi tối đa (Cân bằng / Tiết kiệm) | 2 / 5 phút | 20 / 50 giây (÷6) |
| Chờ trước khi nâng nguồn khi nguồn rẻ không có vị trí | 60 giây | 15 giây |
| Chờ sau lần gửi lỗi đầu tiên | 60 giây | 10 giây |

Trong chế độ demo còn có công tắc **Tuyến mô phỏng**: phát lại một tuyến mẫu (đi 5 m/s trong 90
giây, dừng 60 giây) qua đúng luồng xử lý thật, vì trong phòng không có GPS và Android giới hạn quét
Wi-Fi (vị trí thật về khoảng 20 giây/lần). Ở chế độ demo, chu kỳ lấy mẫu tối đa 5 giây và không lọc
khoảng cách. Kịch bản trình bày và script chuẩn bị một lệnh: [`demo/KICH_BAN_DEMO.md`](demo/KICH_BAN_DEMO.md),
`demo/demo.ps1`.

Phiên chạy ở chế độ demo được gắn nhãn "· demo", có cột `demo` trong CSV và **không** đưa vào biểu
đồ so sánh hay thẻ "Ít gửi nhất" (vì gửi dày hơn thật). Màn Theo dõi hiện "DEMO" cạnh cấu hình.

**4. Nén gzip** (luôn bật): mỗi batch JSON được nén gzip và gửi kèm `Content-Encoding: gzip`. App ghi
cả số byte trước và sau nén. Tỉ lệ nén tăng theo kích thước batch: thử trên emulator, batch 7 mẫu nén
khoảng 3,8×, còn batch 1 mẫu chỉ khoảng 1,1×.

## 3. Chức năng ứng dụng

- Bắt đầu/dừng theo dõi vị trí liên tục; mở lại app vẫn hiện đúng trạng thái đang theo dõi.
- Xin và xử lý quyền vị trí và quyền thông báo (Android 13+).
- Hiển thị kinh độ, vĩ độ, độ chính xác.
- Hiển thị phần trăm pin và trạng thái sạc, cập nhật trực tiếp.
- Chuyển đổi ba chế độ: Tiết kiệm, Cân bằng, Chi tiết.
- Cấu hình URL máy chủ nhận dữ liệu.
- Hiển thị nguồn vị trí, chu kỳ, kích thước batch, số batch đã gửi trong phiên và số mẫu đang chờ.
- Hiển thị tiến độ gom batch, ví dụ "Đang gom batch: 6/10 mẫu".
- Lưu trữ hàng đợi bằng SQLite và tự gửi lại khi có mạng.
- SQLite giữ lại mẫu chưa gửi qua các lần nâng cấp ứng dụng.
- Đo năng lượng theo từng phiên; so sánh cấu hình, xem chi tiết phiên và chia sẻ CSV từ tab **Kết quả**
  hoặc **Cài đặt**. Có thể xoá các phiên đã kết thúc mà không ảnh hưởng phiên đang chạy.
- Giao diện một activity với 3 tab (Theo dõi / Kết quả / Cài đặt); thanh điều hướng "giọt nước"
  có hoạt ảnh chuyển tab 450 ms và tôn trọng cài đặt hoạt ảnh của hệ thống.

## 3.1. Cấu trúc mã nguồn

| File | Vai trò |
|---|---|
| `MainActivity.kt` | Một activity, 3 tab: Theo dõi (trạng thái, chế độ, Bắt đầu/Dừng), Cài đặt (máy chủ, công tắc thí nghiệm); xin quyền |
| `LiquidBottomBar.kt` | Thanh điều hướng giọt nước: chỗ lõm và giọt nước có hoạt ảnh 450 ms khi chuyển tab |
| `TrackingService.kt` | Foreground service: đăng ký vị trí, ghi hàng đợi, quyết định khi nào gửi |
| `TrackingPolicy.kt` | Tính tham số (nguồn, chu kỳ, batch, độ trễ) từ chế độ và mức pin |
| `LocationUploader.kt` | Gửi hàng đợi lên máy chủ theo batch (dùng chung cho service và worker) |
| `UploadWorker.kt` | WorkManager gửi lại khi có mạng |
| `LocationEngine.kt` | Hai cách lấy vị trí: `PlatformEngine` (LocationManager) và `FusedEngine` (Google Play Services) |
| `LocationDatabase.kt` | SQLite: hàng đợi vị trí và bảng phiên đo |
| `SessionRecorder.kt` | Ghi số liệu đo của từng phiên, tính chỉ số, tạo CSV |
| `ResultsScreen.kt` | Tab Kết quả: biểu đồ request/giờ theo cấu hình, cấu hình gửi ít nhất, chi tiết phiên, xuất CSV |
| `server.py` | Máy chủ Flask: nhận batch, lưu SQLite, dashboard, xuất CSV |

## 3.2. Đo lường năng lượng

Mỗi lần bấm **Bắt đầu theo dõi** app mở một **phiên đo**. Mỗi phiên chỉ có một cấu hình (chế độ,
nguồn vị trí Platform/Fused, thích ứng chuyển động, **ngưỡng pin**): đổi bất kỳ mục nào khi đang theo
dõi, kể cả khi pin tụt qua mốc 20% hoặc 15%, app kết thúc phiên cũ và mở phiên mới. Phiên ở ngưỡng pin
thấp được gắn nhãn riêng (ví dụ "Cân bằng · Platform · pin ≤20%") để không bị gộp chung khi so sánh;
chế độ **Chi tiết** luôn tắt thích ứng để làm mốc so sánh. Mỗi phút app ghi một mốc "còn hoạt động"
kèm mức pin; nếu hệ thống tắt app giữa chừng, phiên được đóng tại mốc này. Các chỉ số được ghi:

| Nhóm | Chỉ số | Nguồn dữ liệu |
|---|---|---|
| Năng lượng | % pin đầu/cuối, %/giờ | `ACTION_BATTERY_CHANGED` |
| Năng lượng | Điện lượng tiêu thụ (mAh), mAh/giờ | `BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER` |
| Định vị | Số lần lấy vị trí (GPS/mạng), sai số trung bình | `onLocationChanged` |
| Định vị | Thời gian bật GPS / nguồn mạng / Fused | thời điểm đăng ký và huỷ cập nhật vị trí |
| Thích ứng | Thời gian đứng yên, số lần được đánh thức do di chuyển | `TrackingService` |
| Truyền dữ liệu | Số request thành công/lỗi, request/giờ, byte trước/sau nén gzip | `LocationUploader` |
| Truyền dữ liệu | Số mẫu/request, độ trễ trung bình (ghi nhận → gửi thành công) | `LocationUploader` |

Tab **Kết quả** hiện biểu đồ số request mỗi giờ và cấu hình có số request/giờ thấp nhất; số liệu so sánh
được gộp theo cấu hình (cùng chế độ, nguồn vị trí và thích ứng) rồi chuẩn hoá theo thời gian đo. Danh
sách hiển thị 5 phiên gần đây, có thể mở rộng để xem tất cả; chạm một phiên để xem chi tiết. Nút
**Xuất CSV** trong tab **Kết quả** hoặc **Cài đặt** chia sẻ file
`eco_track_sessions_<thời gian>.csv` để phân tích bằng Excel/Python. **Xoá kết quả đo** chỉ xoá phiên
đã kết thúc, giữ nguyên phiên đang chạy.

Số liệu năng lượng chỉ được tính khi đáng tin: phiên **có lúc cắm sạc** (kể cả cắm cáp USB) hoặc
**ngắn hơn 10 phút** hiện "không đo được" kèm lý do; bộ đếm điện lượng không giảm (máy ảo) cũng hiện
"không đo được" thay vì 0 mAh. Phiên demo và phiên có sạc không đưa vào so sánh cấu hình.

Tab **Kết quả** so một cấu hình (chọn bằng chip, mặc định là cấu hình tiết kiệm nhất) với **mốc Chi
tiết** (ưu tiên Chi tiết · Platform). Trên cùng là con số lớn, ví dụ **−42%**, và hai cục pin "Chi tiết"
/ cấu hình đã tối ưu thể hiện mức hao pin mỗi giờ (chưa đo được mAh thì tạm dùng số lần gửi dữ liệu).
Bên dưới: mục **Giảm thêm** (số lần gửi, thời gian bật GPS, %pin/giờ...) và **Cái giá phải trả** (sai
số, độ trễ tăng), mỗi dòng một con số thay đổi và hai thanh trước/sau. Chưa có phiên Chi tiết thì
app nhắc chạy thêm một phiên làm mốc. Số liệu là **trung bình mọi phiên đo thật cùng cấu hình**
(chuẩn hoá theo giờ), ghi rõ "Trung bình N phiên, tổng X phút" dưới hai cục pin.

Bấm một phiên trong **Các phiên đo** để mở chi tiết phiên đó theo cùng cách trình bày: bản đồ quỹ
đạo, % so với trung bình các phiên Chi tiết, giảm thêm / cái giá phải trả; phiên mốc, phiên demo, mô
phỏng hoặc có sạc chỉ hiện số liệu của chính nó kèm lý do. Số liệu kỹ thuật đầy đủ thu gọn sau nút
"Xem số liệu kỹ thuật".

Lưu ý:

- Trên máy ảo, Fused ở mức cân bằng/tiết kiệm không có vị trí (máy ảo chỉ giả lập GPS) nên sẽ tự nâng
  lên chính xác cao sau khoảng 60 giây; Fused còn gom vị trí tới 60 giây trước khi giao, nên phiên ngắn
  dưới khoảng 2–3 phút có thể chưa có mẫu nào.
- Trên máy ảo, bộ đếm điện lượng đứng yên (luôn 10000 µAh) nên mAh = 0; % pin chỉ đổi khi giả lập
  bằng `adb shell dumpsys battery set level <n>`. Số liệu năng lượng chỉ có ý nghĩa trên **điện thoại thật**.
- Một số máy không hỗ trợ `CHARGE_COUNTER`; khi đó cột mAh để trống, dùng % pin thay thế.
- Khi đang sạc, số liệu pin không có ý nghĩa: hãy rút sạc trong suốt phiên đo.

## 3.3. Quy trình thí nghiệm đề xuất

1. Sạc đầy điện thoại, rút sạc, tắt các ứng dụng chạy nền khác, giữ nguyên độ sáng màn hình (hoặc tắt màn hình).
2. Reset thống kê pin của hệ thống (cần cắm USB debug):

   ```powershell
   adb shell dumpsys batterystats --reset
   ```

3. Chạy lần lượt từng cấu hình với **cùng một quãng đường và cùng thời lượng**. Gợi ý ma trận tối thiểu:
   Chi tiết · Platform (mốc), Cân bằng · Platform, Tiết kiệm · Platform, Tiết kiệm · Fused,
   Tiết kiệm · Fused · thích ứng. Nên có đoạn đứng yên (ví dụ ngồi quán 10 phút) để thấy tác dụng
   của thích ứng chuyển động. Mỗi cấu hình chạy 30–60 phút, đi bộ hoặc đi xe cùng tuyến, lặp lại
   2–3 lần nếu có thể.
4. Sau mỗi chế độ, lưu thống kê của hệ thống để đối chiếu:

   ```powershell
   adb shell dumpsys batterystats vn.tupmdd.energytracking > batterystats_<chế độ>.txt
   ```

   Hoặc xuất `adb bugreport` rồi mở bằng [Battery Historian](https://github.com/google/battery-historian)
   để xem thời gian bật GPS, radio di động, wakelock.
5. Xuất CSV từ app (tab **Kết quả** → nút tải xuống, hoặc **Cài đặt → Xuất CSV**) và từ máy chủ (`/api/export/sessions.csv`).
6. So sánh các chế độ theo bộ ba **năng lượng (mAh/h, %/h) ↔ độ chính xác (sai số TB) ↔ độ trễ (giây)**.

## 3.4. Quyền riêng tư và bảo mật

- Lần đầu bấm **Bắt đầu theo dõi**, app hiện màn **Chia sẻ vị trí**: liệt kê dữ liệu được ghi (vĩ độ,
  kinh độ, sai số, độ cao, tốc độ, thời điểm, mã thiết bị ngẫu nhiên), địa chỉ máy chủ nhận, cảnh báo
  nếu là HTTP không mã hoá. Chỉ theo dõi khi người dùng đồng ý; dừng theo dõi thì không thu thập.
- `network_security_config`: bản **release** chỉ cho HTTPS (HTTP thường chỉ tới `10.0.2.2`/`localhost`);
  bản **debug** cho phép HTTP để gửi tới `server.py` trong mạng LAN.
- Máy chủ thử nghiệm chưa có xác thực; khi triển khai thật cần HTTPS và khoá truy cập (token).

## 3.5. Kiểm thử tự động

```powershell
.\gradlew.bat testDebugUnitTest
```

20 test JVM: bảng tham số `TrackingPolicy` (chế độ, ngưỡng pin 20/15%, chọn nguồn, đứng yên, demo,
khi nào phải đăng ký lại vị trí) và cách tính chỉ số phiên (mAh, %/h, phiên có sạc, phiên ngắn, bộ
đếm đứng yên, phiên demo), và câu so sánh với mốc Chi tiết (`BaselineComparison`).

## 4. Yêu cầu môi trường

- Windows 10/11.
- Android Studio phiên bản hỗ trợ Android Gradle Plugin (AGP) 9.4.0.
- JDK 17 trở lên để khởi động Gradle wrapper. Gradle daemon tự tải JDK 25 theo `gradle/gradle-daemon-jvm.properties`.
- Mã Java/Kotlin được biên dịch ở mức tương thích JVM 17 để chạy trên Android.
- Android SDK API 35.
- Máy ảo Android hoặc điện thoại Android 7.0 (API 24) trở lên.
- Quyền Location và Notification.

## 5. Cách chạy bằng Android Studio

1. Mở Android Studio.
2. Chọn **Open** và mở thư mục dự án (thư mục chứa `settings.gradle.kts`).
3. Đợi Gradle đồng bộ; Android Studio có thể yêu cầu tải SDK API 35.
4. Chọn thiết bị hoặc máy ảo.
5. Nhấn **Run**.
6. Cấp quyền vị trí và thông báo khi app yêu cầu.
7. Chọn chế độ tối ưu, nhập URL máy chủ rồi nhấn **Bắt đầu theo dõi**.

Lưu ý: Máy ảo Android không có GPS thật. Có thể đặt vị trí bằng **Extended Controls > Location** hoặc lệnh `adb emu geo fix <kinh độ> <vĩ độ>`. Máy ảo chỉ giả lập GPS, nên ở chế độ Tiết kiệm app sẽ chờ khoảng 60 giây rồi tự chuyển sang GPS.

## 6. Chạy bằng terminal

Windows PowerShell:

```powershell
cd <thư mục dự án>
.\gradlew.bat assembleDebug
```

Lệnh trên dùng Gradle 9.9.2 qua wrapper. Lần chạy đầu Gradle sẽ tự tải JDK 25 cho daemon.

Cài file APK:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Nếu Gradle không tìm được SDK, thêm `sdk.dir` vào `local.properties`, ví dụ:

```properties
sdk.dir=C:\Users\<TenNguoiDung>\AppData\Local\Android\Sdk
```

## 7. Máy chủ thử nghiệm

URL mặc định dùng cổng ADB của Android Emulator:

```text
http://10.0.2.2:8080/api/locations
```

Nếu dùng điện thoại thật, thay `10.0.2.2` bằng địa chỉ IPv4 của máy tính trong cùng mạng Wi-Fi, ví dụ `http://192.168.1.145:8080/api/locations`. Cho phép Python nhận kết nối qua Windows Firewall nếu được hỏi. Mở `http://127.0.0.1:8080/` trên máy tính để xem dashboard batch và vị trí nhận được. Endpoint `/api/locations` chỉ nhận phương thức `POST`; truy cập trực tiếp bằng trình duyệt không gửi dữ liệu.

Cài Flask và chạy máy chủ có sẵn trong `server.py`:

```bash
python -m pip install flask
python server.py
```

Máy chủ lưu dữ liệu vào file SQLite `eco_track_server.db` cạnh `server.py` (không đưa lên git), nên
tắt máy chủ không mất dữ liệu. Có thể đặt đường dẫn file DB khác qua biến môi trường `ECO_TRACK_DB`.
Chạy `python server.py --reset` để xoá dữ liệu cũ trước một đợt thí nghiệm mới. Dashboard tại `/`
tự cập nhật mỗi 2 giây, hiển thị tổng batch/mẫu/byte, mẫu trung bình mỗi batch, thống kê từng phiên
(thiết bị, phiên/chế độ, số mẫu/batch, byte, sai số và độ trễ) cùng 20 vị trí mới nhất. Các endpoint:

- `GET /health`: kiểm tra máy chủ (`{"status":"ok"}`).
- `GET /api/dashboard`: dữ liệu JSON cho dashboard, gồm tổng quan, phiên và vị trí gần đây.
- `GET /api/export/sessions.csv`: tổng hợp theo phiên.
- `GET /api/export/samples.csv`: toàn bộ mẫu vị trí.
- `POST /api/locations`: nhận batch JSON; chấp nhận gzip và lưu batch/mẫu vào SQLite.

Định dạng payload JSON:

```json
[
  {
    "latitude": 10.762622,
    "longitude": 106.660172,
    "accuracy": 12.5,
    "altitude": 8.0,
    "speed": 1.2,
    "capturedAt": 1730000000000,
    "sessionId": 3,
    "mode": "eco",
    "provider": "network"
  }
]
```

Header `X-Device-Id` chứa mã ngẫu nhiên của điện thoại để máy chủ phân biệt phiên của các máy khác
nhau. Các trường `sessionId`, `mode`, `provider` và header đều không bắt buộc.
