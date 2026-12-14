# Kịch bản demo Eco Track (5 phút)

Mọi lệnh chạy trong PowerShell, tại thư mục `Eco-Track`. Điện thoại cắm USB vào **đúng cổng đã dùng được**.

---

## A. Tối trước buổi bảo vệ: đo số liệu thật cho slide (khoảng 1 giờ 15 phút)

Slide cần số liệu năng lượng thật; trong buổi demo không đo được (cần ≥ 10 phút mỗi cấu hình).

1. **Sạc điện thoại trên 80%** (dưới 20% app tự đổi cấu hình pin yếu, làm lẫn số liệu).
2. Laptop và điện thoại **cùng một Wi-Fi**. Chạy:

   ```powershell
   powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -Measure
   ```

   Lệnh này tắt chế độ demo và tuyến mô phỏng, đặt URL server bằng IP laptop, chạy server với dữ liệu
   thật. Nếu báo điện thoại chưa gọi được tới laptop: cho Python qua Windows Firewall.
3. Trong Cài đặt của app: **Eco Track → Pin → Không giới hạn** (để Xiaomi không tắt app giữa phiên).
   Trong app: **Cài đặt → Xoá kết quả đo** để bỏ các phiên thử nghiệm cũ (nếu không chúng bị gộp
   chung với số liệu thật).
   **Chỗ đo:** trong vùng phủ Wi-Fi nhà (sân, ban công, hành lang ngoài trời), nơi nhìn thấy trời để
   GPS bắt được. Ra ngoài không có mạng thì app vẫn ghi và về nhà tự gửi, nhưng mất số liệu truyền dữ
   liệu và "Tiết kiệm" sẽ tự chuyển sang GPS; dùng 4G thì điện thoại không gọi được server trong mạng nhà.
4. **Rút cáp USB** (cắm cáp là đang sạc, phiên sẽ bị gắn "có sạc" và không được tính).
5. Chạy lần lượt 4 cấu hình, **mỗi cấu hình 15 phút**, đi bộ ngoài trời cùng một tuyến, nên có đoạn
   dừng khoảng 5 phút (để thấy tác dụng của thích ứng):

   | # | Chế độ | Fused (Cài đặt) | Thích ứng (Cài đặt) | Vai trò |
   |---|---|---|---|---|
   | 1 | Chi tiết | tắt | (luôn tắt) | Mốc so sánh |
   | 2 | Cân bằng | tắt | bật | |
   | 3 | Tiết kiệm | tắt | bật | |
   | 4 | Tiết kiệm | bật | bật | Fused + thích ứng |

   Đổi cấu hình khi đang chạy cũng được: app tự kết thúc phiên cũ, mở phiên mới.
6. Tab **Kết quả**: chọn chip **Tiết kiệm Fused + thích ứng** (hoặc cấu hình khác). Con số lớn trên
   cùng là **pin hao giảm bao nhiêu % so với Chi tiết**, hai cục pin cho thấy trước/sau; bên dưới là
   các chỉ số giảm thêm (màu xanh) và cái giá phải trả (màu hổ phách). Chụp màn hình cho từng chip,
   bấm vào phiên Chi tiết và phiên Tiết kiệm để chụp **2 bản đồ quỹ đạo**. Lưu ý: tab Kết quả là
   **trung bình mọi phiên cùng cấu hình**; muốn xem riêng một lần đo thì bấm phiên đó trong "Các phiên đo".
   Xuất CSV (nút tải xuống) để làm bảng trong slide.

Số liệu đưa vào slide: **mAh/giờ, %/giờ, số request/giờ, mẫu/request, sai số TB, độ trễ TB, tỉ lệ nén**,
cho từng cấu hình. Câu kết luận nên có dạng: "Tiết kiệm + thích ứng giảm X% điện năng so với Chi tiết,
đổi lại sai số tăng từ A m lên B m và độ trễ từ C lên D giây".

---

## B. Trước giờ trình bày (10 phút)

- [ ] Điện thoại pin > 50%, cắm USB, **bật Wi-Fi hoặc 4G** (app cần "có mạng" mới gửi).
- [ ] Chạy (cài bản mới nhất và cấu hình demo):

  ```powershell
  powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -Install
  ```

  Phải thấy dòng **SẴN SÀNG DEMO**; trình duyệt mở dashboard `http://127.0.0.1:8080/`.
- [ ] Mở sẵn một cửa sổ PowerShell khác ở thư mục `Eco-Track`, gõ sẵn lệnh cảnh 2 (chưa Enter).
- [ ] **Báo cáo qua Teams:** chia sẻ *cả màn hình laptop*, trên đó có cửa sổ phản chiếu điện thoại
      (scrcpy), dashboard và cửa sổ lệnh. Hoặc vào cuộc họp bằng Teams trên điện thoại và chia sẻ màn
      hình điện thoại (khi đó dashboard/lệnh phải chuyển qua laptop). Thử chia sẻ trước 1 lần.
- [ ] Điện thoại: Tuỳ chọn nhà phát triển → **Không khoá màn hình khi sạc**, để màn hình không tắt.
- [ ] Mở sẵn video dự phòng (mục D).

Script đã cài sẵn: **Tiết kiệm · demo bật · thích ứng bật · tuyến mô phỏng**, pin giả lập "rút sạc",
dữ liệu đi qua cáp USB.

---

## C. Kịch bản 5 phút

Mốc thời gian tính **từ lúc bấm "Bắt đầu theo dõi"** (đã đo khi diễn tập trên điện thoại thật).
Thấy dấu hiệu trên màn hình thì làm bước tiếp, đừng nhìn đồng hồ cứng nhắc.

| Thời điểm | Trên màn hình | Làm gì / nói gì |
|---|---|---|
| Trước khi bấm (20 giây) | Màn Theo dõi, dòng "DEMO · Mô phỏng · Thích ứng bật" | "Chế độ demo chỉ rút ngắn thời gian: độ trễ gửi 5 phút còn 50 giây, đứng yên 3 phút còn 20 giây. Trong phòng không có GPS nên dùng tuyến mô phỏng, đi qua đúng luồng xử lý thật." |
| 0:00 | Bấm **Bắt đầu theo dõi** | |
| 0:05 → 0:50 | "Đang gom batch 3/25 … 9/25 mẫu" | **Cảnh 1: gom batch.** "Không gửi từng mẫu mà gom lại: đủ 25 mẫu hoặc mẫu cũ nhất chờ quá độ trễ tối đa thì mới gửi, nên radio mạng bật ít lần hơn." |
| ≈ 0:50 | "Đã gửi ~10 mẫu (1 batch)", dashboard thêm 1 batch | Chỉ dashboard: một request chứa ~10 mẫu, đã nén gzip (~5 lần). |
| ≈ 0:55 | | **Cảnh 2: mất máy chủ.** Enter lệnh: `powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -ServerOff` |
| 0:55 → 1:45 | Hàng đợi tăng dần | "Mẫu được lưu SQLite, không mất." |
| ≈ 1:45 | "Máy chủ: **Lỗi**", "Gửi thất bại: không kết nối được máy chủ" | "Gửi lỗi một lần rồi nghỉ, thời gian nghỉ tăng gấp đôi; không thử liên tục để khỏi bật radio vô ích. WorkManager sẽ gửi lại." |
| ≈ 1:50 | Chip **"Đứng yên · kiểm tra mỗi 30 giây"** (tuyến dừng) | **Cảnh 3: thích ứng.** "Không ra khỏi bán kính 50 m trong 3 phút (demo: 20 giây) thì chuyển nguồn rẻ nhất, 5 phút lấy 1 lần, không gửi vị trí trùng. Máy thật còn dùng cảm biến chuyển động để thức dậy." |
| ≈ 1:55 | | Enter: `powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -ServerOn` |
| ≈ 2:00 | "Đã gửi N mẫu", hàng đợi về 0, dashboard nhận đủ | "Bật lại server: gửi hết trong vài giây, không mất mẫu nào." |
| ≈ 2:55 | Chip quay lại **"Đang theo dõi"** | "Di chuyển trở lại thì tự quay về cấu hình bình thường." |
| ≈ 3:00 | Bấm **Dừng**, mở tab **Kết quả**, bấm phiên đầu tiên | **Cảnh 4: kết quả.** Chỉ vào con số lớn ("−X% pin hao mỗi giờ so với Chi tiết"), hai cục pin, rồi mục "Cái giá phải trả". Đổi chip để so cấu hình khác. Bản đồ quỹ đạo, số mẫu/request, nén gzip, Wi-Fi/di động. "Phiên demo và phiên có sạc không đưa vào so sánh; điện năng phiên dưới 10 phút ghi 'không đo được' thay vì số sai." |
| 3:30 → 4:30 | Chuyển sang **slide số liệu thật** (mục A) | Kết luận bằng bảng năng lượng ↔ sai số ↔ độ trễ, cấu hình ★ Pareto. |

Còn khoảng 30 giây dự phòng.

---

## D. Sự cố và phương án dự phòng

| Sự cố | Cách xử lý |
|---|---|
| Script báo "Không thấy điện thoại" | Rút cáp, cắm lại đúng cổng; trên điện thoại chọn "Luôn cho phép" |
| Không thấy "Đã gửi" sau 1 phút | Điện thoại đang không có mạng: bật Wi-Fi/4G (app chỉ gửi khi có mạng) |
| Hiện "Đã gửi" ngay từng mẫu, không gom | Đang bị tính là sạc: chạy lại `demo\demo.ps1` (giả lập rút sạc) |
| Teams không chia sẻ được màn hình điện thoại | Chia sẻ **video dự phòng** |

**Video dự phòng** (quay tối nay): chạy `demo\demo.ps1`, dùng trình ghi màn hình của Xiaomi, làm đúng
mục C từ đầu tới cảnh 4 (khoảng 3,5 phút).

---

## E. Câu hỏi thầy có thể hỏi

- **Vì sao dùng tuyến mô phỏng?** Trong phòng không có GPS, Android giới hạn quét Wi-Fi nên vị trí
  về khoảng 20 giây/lần. Mô phỏng chỉ thay *nguồn vị trí*; gom batch, gửi, đứng yên, bản đồ là mã thật.
  Số liệu năng lượng trong slide đo bằng vị trí thật, ngoài trời.
- **Đo điện năng bằng cách nào?** `BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER` (µAh) đầu/cuối phiên,
  chuẩn hoá theo giờ; đối chiếu bằng `dumpsys batterystats` / Battery Historian. Bỏ phiên có sạc và
  phiên dưới 10 phút.
- **Đo là cả máy hay riêng app?** Cả máy: vì vậy giữ nguyên điều kiện (màn hình, tuyến, thời lượng),
  so sánh giữa các cấu hình chứ không lấy số tuyệt đối.
- **Vì sao gom batch tiết kiệm?** Radio 4G sau mỗi lần gửi còn ở trạng thái công suất cao vài giây
  ("đuôi" năng lượng); gửi 1 lần 25 mẫu rẻ hơn 25 lần 1 mẫu. App ghi số lần gửi qua Wi-Fi/di động.
- **Doze thì sao?** Đặt alarm `setAndAllowWhileIdle` đúng hạn gửi và giữ wakelock khi gửi; đã thử ép
  Doze sâu trên điện thoại thật, mẫu vẫn gửi đúng hạn.
- **Fused khác Platform?** Fused (Google Play Services) tự phối hợp GPS/Wi-Fi/cell và gom vị trí ở
  phần cứng; Platform để app tự chọn GPS hoặc mạng.
- **Bảo mật, quyền riêng tư?** Màn đồng ý trước khi theo dõi; bản release chỉ cho HTTPS; chỉ thu thập
  khi đang theo dõi.
- **Tối ưu thể hiện ở đâu?** Tab Kết quả: con số lớn là % giảm điện năng so với Chi tiết; "Giảm thêm"
  là số lần gửi (gom batch) và thời gian bật GPS (nguồn rẻ); "Cái giá phải trả" là sai số, độ trễ.
- **Kiểm thử?** 20 unit test cho bảng tham số và cách tính chỉ số (`.\gradlew.bat testDebugUnitTest`).

---

## F. Sau buổi demo

```powershell
powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -End
```

Trả lại trạng thái pin thật, gỡ cổng USB, tắt server demo. Muốn đo thật tiếp thì chạy `-Measure`.
