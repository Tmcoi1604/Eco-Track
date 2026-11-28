from datetime import datetime
from threading import Lock

from flask import Flask, jsonify, request

app = Flask(__name__)

state_lock = Lock()
received_batches = 0
received_samples = 0
last_received_at = None
recent_samples = []


@app.get("/")
def index():
    return """
    <!doctype html>
    <html lang="vi">
      <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Eco Track - Máy chủ</title>
        <style>
          :root { color-scheme: light; font-family: system-ui, sans-serif; }
          * { box-sizing: border-box; }
          body {
            align-items: center;
            background: #f1f5f3;
            color: #17352b;
            display: flex;
            justify-content: center;
            margin: 0;
            min-height: 100vh;
            padding: 24px;
            box-sizing: border-box;
          }
          main {
            background: #fff;
            border: 1px solid #dce7e1;
            border-radius: 20px;
            box-shadow: 0 12px 36px #17352b14;
            max-width: 1440px;
            padding: 32px;
            width: 100%;
          }
          .status { color: #087c59; font-weight: 700; }
          .metrics {
            display: grid;
            gap: 12px;
            grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
            margin: 24px 0;
          }
          .metric {
            background: #edf4f0;
            border-radius: 12px;
            padding: 16px;
          }
          .metric strong { display: block; font-size: 1.7rem; margin-top: 6px; }
          .table-wrap { overflow-x: auto; }
          table {
            border-collapse: collapse;
            table-layout: fixed;
            text-align: left;
            width: 100%;
          }
          th, td { border-bottom: 1px solid #dce7e1; padding: 10px 8px; }
          td { overflow-wrap: anywhere; }
          th { color: #526a60; font-size: .85rem; }
          code {
            background: #edf4f0;
            border-radius: 6px;
            color: #17352b;
            display: inline-block;
            padding: 8px 10px;
            overflow-wrap: anywhere;
          }
          p { line-height: 1.6; }
        </style>
      </head>
      <body>
        <main>
          <p id="connection" class="status">● Máy chủ Eco Track đang hoạt động</p>
          <h1>Bảng theo dõi Eco Track</h1>
          <p>Dữ liệu cập nhật tự động mỗi 2 giây. Điện thoại chỉ gửi mẫu sau khi nhận
             được vị trí GPS hoặc mạng.</p>
          <section class="metrics">
            <div class="metric">Batch đã nhận<strong id="batches">0</strong></div>
            <div class="metric">Mẫu vị trí đã nhận<strong id="samples">0</strong></div>
          </section>
          <p>Lần máy chủ nhận dữ liệu gần nhất: <span id="lastReceived">Chưa nhận dữ liệu</span></p>
          <h2>Các vị trí mới nhất</h2>
          <div class="table-wrap">
            <table>
              <thead><tr><th>Vĩ độ</th><th>Kinh độ</th><th>Độ chính xác</th><th>Độ cao</th><th>Tốc độ</th><th>Điện thoại ghi nhận lúc</th><th>Máy chủ nhận lúc</th></tr></thead>
              <tbody id="locations"></tbody>
            </table>
          </div>
          <p>Endpoint nhận dữ liệu: <code>POST /api/locations</code></p>
        </main>
        <script>
          const localDateTime = value => {
            if (value == null || value === "") return "—";
            const date = new Date(value);
            if (Number.isNaN(date.getTime())) return "—";
            return new Intl.DateTimeFormat("vi-VN", {
              dateStyle: "short",
              timeStyle: "medium"
            }).format(date);
          };

          async function refreshDashboard() {
            const connection = document.getElementById("connection");
            try {
              const response = await fetch("/api/dashboard");
              if (!response.ok) throw new Error("HTTP " + response.status);
              const data = await response.json();
              connection.textContent = "● Máy chủ Eco Track đang hoạt động";
              document.getElementById("batches").textContent = data.batches_received;
              document.getElementById("samples").textContent = data.samples_received;
              const lastReceived = localDateTime(data.last_received_at);
              document.getElementById("lastReceived").textContent =
                lastReceived === "—" ? "Chưa nhận dữ liệu" : lastReceived;
              const body = document.getElementById("locations");
              body.replaceChildren();
              for (const sample of data.recent_samples.slice().reverse()) {
                const row = document.createElement("tr");
                for (const value of [
                  sample.latitude,
                  sample.longitude,
                  sample.accuracy == null ? "—" : sample.accuracy + " m",
                  sample.altitude == null ? "—" : sample.altitude + " m",
                  sample.speed == null ? "—" : sample.speed + " m/s",
                  localDateTime(sample.capturedAt),
                  localDateTime(sample.receivedAt)
                ]) {
                  const cell = document.createElement("td");
                  cell.textContent = value == null ? "—" : String(value);
                  row.appendChild(cell);
                }
                body.appendChild(row);
              }
            } catch (error) {
              connection.textContent = "Không tải được dữ liệu: " + error.message;
            }
          }
          refreshDashboard();
          setInterval(refreshDashboard, 2000);
        </script>
      </body>
    </html>
    """


@app.get("/health")
def health():
    return jsonify(status="ok")


@app.get("/api/dashboard")
def dashboard():
    with state_lock:
        return jsonify(
            status="ok",
            batches_received=received_batches,
            samples_received=received_samples,
            last_received_at=last_received_at,
            recent_samples=recent_samples[-20:],
        )


@app.post("/api/locations")
def locations():
    data = request.get_json(silent=True)
    if not isinstance(data, list) or any(not isinstance(row, dict) for row in data):
        return jsonify(error="Expected a JSON array of location samples"), 400

    received_at = datetime.now().astimezone().isoformat(timespec="seconds")
    samples = [dict(row, receivedAt=received_at) for row in data]
    global received_batches, received_samples, last_received_at
    with state_lock:
        received_batches += 1
        received_samples += len(samples)
        last_received_at = received_at
        recent_samples.extend(samples)
        del recent_samples[:-100]

    print(f"Received batch of {len(samples)} location samples at {received_at}")
    return jsonify(received=len(data))


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=8080)