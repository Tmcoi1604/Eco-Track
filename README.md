# Eco Track - Tối ưu điện năng cho ứng dụng định vị và truyền dữ liệu liên tục

## 1. Đề tài nghiên cứu

**Tối ưu điện năng tiêu thụ cho ứng dụng di động định vị và truyền dữ liệu liên tục**

Eco Track là ứng dụng Android mô phỏng một hệ thống theo dõi vị trí liên tục với mục tiêu giảm tiêu thụ pin mà vẫn duy trì mức độ chính xác và độ trễ truyền dữ liệu phù hợp. Ứng dụng ghi mẫu GPS/Wifi/cell, gom dữ liệu thành batch và gửi lên máy chủ HTTP. Khi không có mạng, mẫu vị trí được giữ trong SQLite để truyền lại sau.

## 2. Mô tả các phương án tối ưu

| Phương án | Chu kỳ lấy vị trí | Khoảng cách tối thiểu | Batch mặc định | Mục tiêu |
|---|---:|---:|---:|---|
| Tiết kiệm | 30 giây | 50 m | 25 mẫu | Giảm bật GPS và số lần truyền mạng |
| Cân bằng | 15 giây | 25 m | 10 mẫu | Cân bằng độ chính xác và năng lượng |
| Chi tiết | 5 giây | 5 m | 1 mẫu | Ưu tiên độ chính xác cho thí nghiệm |

Các cơ chế tối ưu khác:

- Khi pin còn 20% trở xuống, app tăng kích thước batch để giảm số lần radio mạng hoạt động.
- Khi pin còn 15% trở xuống, app chuyển chu kỳ lấy vị trí xuống 60 giây và chỉ nhận mẫu khi di chuyển ít nhất 150 m.
- App sử dụng dịch vụ foreground để duy trì theo dõi; thông báo cho phép người dùng dừng trực tiếp.
- App gom vị trí theo batch thay vì gửi từng HTTP request.
- SQLite lưu hàng đợi khi mất mạng hoặc máy chủ chưa sẵn sàng.
- Tần suất lấy mẫu động theo chế độ và mức pin thay vì cố định.
- Chọn GPS hoặc network provider theo tính khả dụng của thiết bị.
- Gửi dữ liệu không đồng bộ để không chặn luồng giao diện.

## 3. Chức năng ứng dụng

- Bắt đầu/dừng theo dõi vị trí liên tục.
- Xin và xử lý quyền vị trí với Android 13+ notification permission.
- Hiển thị kinh độ, vĩ độ, độ chính xác GPS.
- Hiển thị phần trăm pin và trạng thái sạc.
- Chuyển đổi ba chế độ: Tiết kiệm, Cân bằng, Chi tiết.
- Cấu hình URL máy chủ nhận dữ liệu.
- Hiển thị chu kỳ lấy mẫu hiện tại.
- Hiển thị số batch đã gửi và số mẫu đang chờ trong hàng đợi.
- Tự động tạm dừng lấy vị trí ở ngưỡng pin cực thấp.
- Lưu trữ hàng đợi dữ liệu bằng SQLite khi mất kết nối.

## 4. Yêu cầu môi trường

- Windows 10/11.
- Android Studio phiên bản hỗ trợ Android Gradle Plugin (AGP) 9.4.0.
- JDK 27 để chạy Gradle.
- Mã Java/Kotlin được biên dịch ở mức tương thích JVM 17 để chạy trên Android.
- Android SDK API 35.
- Máy ảo Android hoặc điện thoại Android 7.0 (API 24) trở lên.
- Quyền Location và Notification.

## 5. Cách chạy bằng Android Studio

1. Mở Android Studio.
2. Chọn **Open** và mở thư mục `F:\TUPMDD`.
3. Trong **Settings > Build, Execution, Deployment > Build Tools > Gradle**, chọn JDK 27 làm **Gradle JDK**. Đợi Gradle đồng bộ; Android Studio có thể yêu cầu tải SDK API 35.
4. Chọn thiết bị hoặc máy ảo.
5. Nhấn **Run**.
6. Cấp quyền vị trí và thông báo khi app yêu cầu.
7. Chọn chế độ tối ưu, nhập URL máy chủ rồi nhấn **Bắt đầu theo dõi**.

Lưu ý: Máy ảo Android không có GPS thật. Có thể đặt vị trí bằng **Extended Controls > Location** trước khi chạy.

## 6. Chạy bằng terminal

Windows PowerShell:

```powershell
cd F:\TUPMDD
.\gradlew.bat assembleDebug
```

Lệnh trên dùng Gradle 9.9.2 qua wrapper, phiên bản hỗ trợ chạy trên JDK 27. Đảm bảo `JAVA_HOME` hoặc Gradle JDK trong Android Studio trỏ đến JDK 27.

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

Định dạng payload JSON:

```json
[
  {
    "latitude": 10.762622,
    "longitude": 106.660172,
    "accuracy": 12.5,
    "altitude": 8.0,
    "speed": 1.2,
    "capturedAt": 1730000000000
  }
]
```
