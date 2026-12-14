<#
  Chuẩn bị / kết thúc buổi demo Eco Track trong một lệnh.

  Chuẩn bị (chạy trước giờ trình bày, điện thoại cắm USB, đã bật Gỡ lỗi USB):
      powershell -ExecutionPolicy Bypass -File demo\demo.ps1
  Cài lại bản build mới nhất trước khi chuẩn bị:
      powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -Install
  Kết thúc (trả lại trạng thái pin thật, tắt server demo):
      powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -End

  Script làm gì:
  - adb reverse cổng 8080: điện thoại gửi tới http://127.0.0.1:8080 qua cáp USB, không phụ thuộc
    Wi-Fi phòng học (điện thoại vẫn cần có mạng Wi-Fi hoặc 4G để app coi là "có mạng").
  - Cài sẵn app: chế độ Tiết kiệm, chế độ demo BẬT, thích ứng BẬT, tuyến mô phỏng BẬT (trong phòng
    không có GPS và vị trí thật về ~20 giây/lần). Thêm -RealLocation để dùng vị trí thật.
  - Giả lập "rút sạc" (dumpsys battery unplug): cắm USB bị tính là đang sạc, khi đó app gửi ngay
    từng mẫu và không thấy được việc gom batch.
  - Chạy server.py với file dữ liệu riêng demo_server.db (làm mới mỗi lần), mở dashboard.
  Dữ liệu đo thật trong eco_track_server.db không bị đụng tới.
#>
param(
    [switch]$End,
    [switch]$Install,
    # Dùng vị trí thật thay cho tuyến mô phỏng (chỉ nên dùng khi đứng ngoài trời/gần cửa sổ).
    [switch]$RealLocation,
    # Cảnh 2: tắt / bật lại server demo (dữ liệu demo giữ nguyên).
    [switch]$ServerOff,
    [switch]$ServerOn,
    # Đo số liệu thật: tắt demo/mô phỏng, gửi qua Wi-Fi tới IP laptop, server dùng dữ liệu thật.
    [switch]$Measure
)

$ErrorActionPreference = 'Stop'
# adb trả về UTF-8 (tiếng Việt trong file cài đặt của app): đọc đúng mã hoá.
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$pkg = 'vn.tupmdd.energytracking'
$project = Split-Path -Parent $PSScriptRoot
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }
$demoDb = Join-Path $project 'demo_server.db'

function Invoke-Adb([string[]]$adbArgs) {
    # adb in cả thông báo bình thường ra stderr; PowerShell 5.1 coi đó là lỗi nếu để 'Stop'.
    $ErrorActionPreference = 'Continue'
    $out = (& $adb @adbArgs 2>&1 | ForEach-Object { "$_" }) -join "`n"
    if ($LASTEXITCODE -ne 0) { throw "adb $($adbArgs -join ' ') lỗi: $out" }
    return $out
}

function Set-Pref([string]$xmlText, [string]$type, [string]$name, [string]$value) {
    # Xoá khoá cũ (bất kể kiểu) rồi thêm giá trị mới ngay trước </map>.
    $xmlText = [regex]::Replace($xmlText, "\s*<\w+ name=""$([regex]::Escape($name))""[^>]*?(/>|>[^<]*</\w+>)", '')
    if ($type -eq 'string') {
        $entry = "    <string name=""$name"">$value</string>"
    } else {
        $entry = "    <$type name=""$name"" value=""$value"" />"
    }
    return $xmlText -replace '</map>', "$entry`n</map>"
}

function Write-Prefs([string]$xmlText) {
    $tmp = Join-Path $env:TEMP 'eco_track_demo_prefs.xml'
    [IO.File]::WriteAllText($tmp, $xmlText, (New-Object Text.UTF8Encoding($false)))
    Invoke-Adb @('push', $tmp, '/data/local/tmp/eco_track_demo.xml') | Out-Null
    Invoke-Adb @('shell', "run-as $pkg sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/eco_track_demo.xml > shared_prefs/eco_track.xml'") | Out-Null
    & $adb shell rm /data/local/tmp/eco_track_demo.xml | Out-Null
    Remove-Item $tmp
}

function Stop-DemoServer {
    Get-CimInstance Win32_Process -Filter "Name='python.exe'" |
        Where-Object { $_.CommandLine -like '*server.py*' } |
        ForEach-Object {
            Stop-Process -Id $_.ProcessId -Force
            Wait-Process -Id $_.ProcessId -Timeout 5 -ErrorAction SilentlyContinue
        }
}

# ------------------------------------------------------------------ kiểm tra điện thoại
$devices = (& $adb devices) | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' }
if (-not $devices) {
    Write-Host 'Không thấy điện thoại. Cắm cáp (đúng cổng USB đã dùng được), bật Gỡ lỗi USB, chọn "Luôn cho phép".' -ForegroundColor Red
    exit 1
}

function Start-DemoServer {
    $env:ECO_TRACK_DB = $demoDb
    Start-Process -FilePath 'python' -ArgumentList "`"$(Join-Path $project 'server.py')`"" -WorkingDirectory $project
    Remove-Item Env:\ECO_TRACK_DB
    $ok = $false
    for ($i = 0; $i -lt 20 -and -not $ok; $i++) {
        Start-Sleep -Milliseconds 500
        try { $ok = (Invoke-WebRequest 'http://127.0.0.1:8080/' -UseBasicParsing -TimeoutSec 2).StatusCode -eq 200 } catch { }
    }
    if (-not $ok) { throw 'Server không chạy. Kiểm tra: python -m pip install flask' }
}

if ($ServerOff) {
    Stop-DemoServer
    Write-Host 'Đã TẮT server demo. Trên điện thoại: mẫu nằm lại trong hàng đợi, app không thử gửi liên tục.' -ForegroundColor Yellow
    exit 0
}
if ($ServerOn) {
    Start-DemoServer
    Write-Host 'Đã BẬT lại server demo. Hàng đợi sẽ được gửi trong vòng khoảng 20 giây.' -ForegroundColor Green
    exit 0
}

if ($Measure) {
    & $adb shell dumpsys battery reset | Out-Null
    try { Invoke-Adb @('reverse', '--remove', 'tcp:8080') | Out-Null } catch { }  # chưa có thì thôi
    $ip = (Get-NetIPAddress -AddressFamily IPv4 -InterfaceAlias 'Wi-Fi' -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '169.254*' } | Select-Object -First 1).IPAddress
    if (-not $ip) { throw 'Không thấy IP Wi-Fi của laptop. Hãy nối laptop vào Wi-Fi (cùng mạng với điện thoại).' }
    Invoke-Adb @('shell', 'am', 'force-stop', $pkg) | Out-Null
    $xml = (& $adb shell run-as $pkg cat 'shared_prefs/eco_track.xml' 2>$null) -join "`n"
    if ($xml -notmatch '<map') { $xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>`n<map>`n</map>" }
    $xml = Set-Pref $xml 'string' 'server_url' "http://${ip}:8080/api/locations"
    $xml = Set-Pref $xml 'boolean' 'demo_mode' 'false'
    $xml = Set-Pref $xml 'boolean' 'demo_replay' 'false'
    $xml = Set-Pref $xml 'boolean' 'is_tracking' 'false'
    Write-Prefs $xml
    Stop-DemoServer
    # Server dùng file dữ liệu thật mặc định (eco_track_server.db), không xoá dữ liệu cũ.
    Start-Process -FilePath 'python' -ArgumentList "`"$(Join-Path $project 'server.py')`"" -WorkingDirectory $project
    Start-Sleep -Seconds 2
    $phone = (& $adb shell curl -s -m 5 -o /dev/null -w '%{http_code}' "http://${ip}:8080/") -join ''
    Write-Host ''
    Write-Host "SẴN SÀNG ĐO THẬT: server http://${ip}:8080/ (dữ liệu thật eco_track_server.db)" -ForegroundColor Green
    if ($phone -ne '200') {
        Write-Host '  ! Điện thoại chưa gọi được tới laptop: kiểm tra cùng Wi-Fi và Windows Firewall cho phép Python.' -ForegroundColor Yellow
    }
    Write-Host '  - Chế độ demo và tuyến mô phỏng đã TẮT. Rút cáp USB trước khi bấm Bắt đầu.'
    exit 0
}

if ($End) {
    & $adb shell dumpsys battery reset | Out-Null
    try { Invoke-Adb @('reverse', '--remove', 'tcp:8080') | Out-Null } catch { }  # chưa có thì thôi
    Stop-DemoServer
    Write-Host 'Đã kết thúc demo: trả lại trạng thái pin thật, gỡ adb reverse, tắt server demo.' -ForegroundColor Green
    Write-Host 'Nhớ TẮT "Chế độ demo" trong Cài đặt trước khi đo số liệu thật.'
    exit 0
}

# ------------------------------------------------------------------ cài app (tuỳ chọn)
if ($Install) {
    $apk = Join-Path $project 'app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path $apk)) { throw "Chưa có $apk, hãy build trước: .\gradlew.bat assembleDebug" }
    Write-Host 'Cài bản build mới nhất...'
    Invoke-Adb @('install', '-r', '-g', $apk) | Out-Null
}

# ------------------------------------------------------------------ cấu hình app
Write-Host 'Cấu hình app cho demo...'
Invoke-Adb @('shell', 'am', 'force-stop', $pkg) | Out-Null
$prefsPath = 'shared_prefs/eco_track.xml'
$xml = (& $adb shell run-as $pkg cat $prefsPath 2>$null) -join "`n"
if ($xml -notmatch '<map') {
    $xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>`n<map>`n</map>"
}


$xml = Set-Pref $xml 'string' 'server_url' 'http://127.0.0.1:8080/api/locations'
$xml = Set-Pref $xml 'string' 'mode' 'eco'
$xml = Set-Pref $xml 'string' 'engine' 'platform'
$xml = Set-Pref $xml 'boolean' 'demo_mode' 'true'
$xml = Set-Pref $xml 'boolean' 'adaptive_motion' 'true'
$xml = Set-Pref $xml 'boolean' 'demo_replay' $(if ($RealLocation) { 'false' } else { 'true' })
$xml = Set-Pref $xml 'boolean' 'is_tracking' 'false'
$xml = Set-Pref $xml 'int' 'sent_batches' '0'
$xml = Set-Pref $xml 'string' 'server_status' 'Sẵn sàng demo'

Write-Prefs $xml

# ------------------------------------------------------------------ mạng, pin
Invoke-Adb @('reverse', 'tcp:8080', 'tcp:8080') | Out-Null
Invoke-Adb @('shell', 'dumpsys', 'battery', 'unplug') | Out-Null

# ------------------------------------------------------------------ server demo
Stop-DemoServer
for ($i = 0; $i -lt 10 -and (Test-Path $demoDb); $i++) {
    try { Remove-Item $demoDb -ErrorAction Stop } catch { Start-Sleep -Milliseconds 500 }
}
Start-DemoServer
Start-Process 'http://127.0.0.1:8080/'

# ------------------------------------------------------------------ mở app
Invoke-Adb @('shell', 'am', 'start', '-n', "$pkg/.MainActivity") | Out-Null

$net = (& $adb shell dumpsys connectivity) | Select-String -Pattern 'Active default network: (\S+)' | Select-Object -First 1
Write-Host ''
Write-Host 'SẴN SÀNG DEMO' -ForegroundColor Green
Write-Host "  - App: Tiết kiệm · demo BẬT · thích ứng BẬT · $(if ($RealLocation) { 'vị trí thật' } else { 'tuyến mô phỏng (đi 90 giây, dừng 60 giây)' })"
Write-Host '  - Server demo: http://127.0.0.1:8080/ (đã mở trình duyệt), dữ liệu riêng demo_server.db'
Write-Host '  - Pin giả lập "rút sạc"; dữ liệu đi qua cáp USB (adb reverse)'
if (-not $net -or $net -match 'none') {
    Write-Host '  ! Điện thoại đang KHÔNG có mạng: bật Wi-Fi hoặc 4G, nếu không app sẽ chờ mạng và không gửi.' -ForegroundColor Yellow
}
Write-Host ''
Write-Host 'Xong buổi demo chạy:  powershell -ExecutionPolicy Bypass -File demo\demo.ps1 -End'
