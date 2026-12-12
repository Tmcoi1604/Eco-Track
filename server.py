import csv
import gzip
import io
import json
import os
import sqlite3
import sys
import time
from datetime import datetime

from flask import Flask, Response, jsonify, request

app = Flask(__name__)

DB_PATH = os.environ.get(
    "ECO_TRACK_DB", os.path.join(os.path.dirname(os.path.abspath(__file__)), "eco_track_server.db")
)

SCHEMA = """
CREATE TABLE IF NOT EXISTS batches (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id TEXT,
    session_id INTEGER,
    mode TEXT,
    received_ms INTEGER NOT NULL,
    samples INTEGER NOT NULL,
    bytes INTEGER,
    raw_bytes INTEGER
);
CREATE TABLE IF NOT EXISTS samples (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    batch_id INTEGER NOT NULL REFERENCES batches(id),
    device_id TEXT,
    session_id INTEGER,
    mode TEXT,
    provider TEXT,
    latitude REAL,
    longitude REAL,
    accuracy REAL,
    altitude REAL,
    speed REAL,
    captured_at INTEGER,
    received_ms INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_samples_session ON samples(device_id, session_id);
"""

# Nhóm theo phiên: một phiên = một chế độ trên một điện thoại.
SESSIONS_SQL = """
SELECT s.device_id, s.session_id, s.mode,
       COUNT(*) AS samples,
       COUNT(DISTINCT s.batch_id) AS batches,
       MIN(s.captured_at) AS first_captured,
       MAX(s.captured_at) AS last_captured,
       AVG(s.accuracy) AS avg_accuracy,
       AVG(s.received_ms - s.captured_at) / 1000.0 AS avg_latency_s,
       MAX(s.received_ms - s.captured_at) / 1000.0 AS max_latency_s,
       (SELECT COALESCE(SUM(b.bytes), 0) FROM batches b
         WHERE b.device_id IS s.device_id AND b.session_id IS s.session_id) AS bytes,
       (SELECT COALESCE(SUM(COALESCE(b.raw_bytes, b.bytes)), 0) FROM batches b
         WHERE b.device_id IS s.device_id AND b.session_id IS s.session_id) AS raw_bytes
FROM samples s
GROUP BY s.device_id, s.session_id, s.mode
ORDER BY MAX(s.received_ms) DESC
"""


def get_db():
    connection = sqlite3.connect(DB_PATH)
    connection.row_factory = sqlite3.Row
    return connection


def init_db():
    with get_db() as connection:
        connection.executescript(SCHEMA)
        columns = {row["name"] for row in connection.execute("PRAGMA table_info(batches)")}
        if "raw_bytes" not in columns:  # nâng cấp file dữ liệu của Giai đoạn 2
            connection.execute("ALTER TABLE batches ADD COLUMN raw_bytes INTEGER")


def iso(ms):
    if ms is None:
        return None
    return datetime.fromtimestamp(ms / 1000).astimezone().isoformat(timespec="seconds")


def number(value):
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def session_rows(connection):
    rows = []
    for row in connection.execute(SESSIONS_SQL):
        item = dict(row)
        item["compression_ratio"] = (
            round(item["raw_bytes"] / item["bytes"], 2) if item["bytes"] else None
        )
        item["samples_per_batch"] = (
            round(item["samples"] / item["batches"], 2) if item["batches"] else None
        )
        rows.append(item)
    return rows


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
          .metric strong { display: block; font-size: 1.7rem; margin-top: 6px; font-variant-numeric: tabular-nums; }
          .table-wrap { overflow-x: auto; }
          table {
            border-collapse: collapse;
            text-align: left;
            width: 100%;
          }
          th, td { border-bottom: 1px solid #dce7e1; padding: 10px 8px; }
          td { overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
          th { color: #526a60; font-size: .85rem; }
          code {
            background: #edf4f0;
            border-radius: 6px;
            color: #17352b;
            display: inline-block;
            padding: 8px 10px;
            overflow-wrap: anywhere;
          }
          a { color: #087c59; }
          p { line-height: 1.6; }
        </style>
      </head>
      <body>
        <main>
          <p id="connection" class="status">● Máy chủ Eco Track đang hoạt động</p>
          <h1>Bảng theo dõi Eco Track</h1>
          <p>Dữ liệu lưu trong SQLite và cập nhật tự động mỗi 2 giây.
             Xuất dữ liệu: <a href="/api/export/sessions.csv">sessions.csv</a> ·
             <a href="/api/export/samples.csv">samples.csv</a></p>
          <section class="metrics">
            <div class="metric">Batch đã nhận<strong id="batches">0</strong></div>
            <div class="metric">Mẫu vị trí đã nhận<strong id="samples">0</strong></div>
            <div class="metric">Byte đã nhận<strong id="bytes">0</strong></div>
            <div class="metric">Mẫu / batch<strong id="perBatch">—</strong></div>
          </section>
          <p>Lần máy chủ nhận dữ liệu gần nhất: <span id="lastReceived">Chưa nhận dữ liệu</span></p>
          <h2>Các phiên đo</h2>
          <div class="table-wrap">
            <table>
              <thead><tr><th>Thiết bị</th><th>Phiên</th><th>Chế độ</th><th>Mẫu</th><th>Batch</th><th>Mẫu/batch</th><th>Byte (nén)</th><th>Tỉ lệ nén</th><th>Sai số TB</th><th>Độ trễ TB</th><th>Độ trễ lớn nhất</th></tr></thead>
              <tbody id="sessions"></tbody>
            </table>
          </div>
          <h2>Các vị trí mới nhất</h2>
          <div class="table-wrap">
            <table>
              <thead><tr><th>Phiên</th><th>Chế độ</th><th>Nguồn</th><th>Vĩ độ</th><th>Kinh độ</th><th>Độ chính xác</th><th>Tốc độ</th><th>Điện thoại ghi nhận lúc</th><th>Máy chủ nhận lúc</th></tr></thead>
              <tbody id="locations"></tbody>
            </table>
          </div>
          <p>Endpoint nhận dữ liệu: <code>POST /api/locations</code></p>
        </main>
        <script>
          const modeLabel = mode => ({eco: "Tiết kiệm", balanced: "Cân bằng", precision: "Chi tiết"})[mode] || "—";
          const localDateTime = value => {
            if (value == null || value === "") return "—";
            const date = new Date(value);
            if (Number.isNaN(date.getTime())) return "—";
            return new Intl.DateTimeFormat("vi-VN", {
              dateStyle: "short",
              timeStyle: "medium"
            }).format(date);
          };
          const fixed = (value, digits, unit = "") =>
            value == null ? "—" : Number(value).toFixed(digits) + unit;

          function fillTable(id, rows) {
            const body = document.getElementById(id);
            body.replaceChildren();
            for (const values of rows) {
              const row = document.createElement("tr");
              for (const value of values) {
                const cell = document.createElement("td");
                cell.textContent = value == null ? "—" : String(value);
                row.appendChild(cell);
              }
              body.appendChild(row);
            }
          }

          async function refreshDashboard() {
            const connection = document.getElementById("connection");
            try {
              const response = await fetch("/api/dashboard");
              if (!response.ok) throw new Error("HTTP " + response.status);
              const data = await response.json();
              connection.textContent = "● Máy chủ Eco Track đang hoạt động";
              document.getElementById("batches").textContent = data.batches_received;
              document.getElementById("samples").textContent = data.samples_received;
              document.getElementById("bytes").textContent = data.bytes_received;
              document.getElementById("perBatch").textContent = data.batches_received
                ? (data.samples_received / data.batches_received).toFixed(1) : "—";
              const lastReceived = localDateTime(data.last_received_at);
              document.getElementById("lastReceived").textContent =
                lastReceived === "—" ? "Chưa nhận dữ liệu" : lastReceived;
              fillTable("sessions", data.sessions.map(s => [
                s.device_id, s.session_id, modeLabel(s.mode), s.samples, s.batches,
                fixed(s.samples_per_batch, 1), s.bytes, fixed(s.compression_ratio, 1, "×"), fixed(s.avg_accuracy, 1, " m"),
                fixed(s.avg_latency_s, 0, " s"), fixed(s.max_latency_s, 0, " s")
              ]));
              fillTable("locations", data.recent_samples.map(s => [
                s.session_id, modeLabel(s.mode), s.provider, s.latitude, s.longitude,
                s.accuracy == null ? null : s.accuracy + " m",
                s.speed == null ? null : s.speed + " m/s",
                localDateTime(s.captured_at), localDateTime(s.received_ms)
              ]));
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
    with get_db() as connection:
        totals = connection.execute(
            "SELECT COUNT(*) AS batches, COALESCE(SUM(samples), 0) AS samples, "
            "COALESCE(SUM(bytes), 0) AS bytes, MAX(received_ms) AS last FROM batches"
        ).fetchone()
        recent = [
            dict(row)
            for row in connection.execute(
                "SELECT session_id, mode, provider, latitude, longitude, accuracy, altitude, "
                "speed, captured_at, received_ms FROM samples ORDER BY id DESC LIMIT 20"
            )
        ]
        return jsonify(
            status="ok",
            batches_received=totals["batches"],
            samples_received=totals["samples"],
            bytes_received=totals["bytes"],
            last_received_at=iso(totals["last"]),
            sessions=session_rows(connection),
            recent_samples=recent,
        )


@app.post("/api/locations")
def locations():
    body = request.get_data()
    raw = body
    try:
        if request.headers.get("Content-Encoding", "").lower() == "gzip":
            raw = gzip.decompress(body)
        data = json.loads(raw.decode("utf-8"))
    except (OSError, ValueError):
        data = None
    if not isinstance(data, list) or any(not isinstance(row, dict) for row in data):
        return jsonify(error="Expected a JSON array of location samples"), 400

    received_ms = int(time.time() * 1000)
    device_id = request.headers.get("X-Device-Id")
    first = data[0] if data else {}
    with get_db() as connection:
        cursor = connection.execute(
            "INSERT INTO batches (device_id, session_id, mode, received_ms, samples, bytes, raw_bytes) "
            "VALUES (?, ?, ?, ?, ?, ?, ?)",
            (
                device_id,
                number(first.get("sessionId")),
                first.get("mode"),
                received_ms,
                len(data),
                len(body),
                len(raw),
            ),
        )
        batch_id = cursor.lastrowid
        connection.executemany(
            "INSERT INTO samples (batch_id, device_id, session_id, mode, provider, latitude, "
            "longitude, accuracy, altitude, speed, captured_at, received_ms) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            [
                (
                    batch_id,
                    device_id,
                    number(row.get("sessionId")),
                    row.get("mode"),
                    row.get("provider"),
                    number(row.get("latitude")),
                    number(row.get("longitude")),
                    number(row.get("accuracy")),
                    number(row.get("altitude")),
                    number(row.get("speed")),
                    number(row.get("capturedAt")),
                    received_ms,
                )
                for row in data
            ],
        )

    print(f"Received batch of {len(data)} location samples at {iso(received_ms)}")
    return jsonify(received=len(data))


def csv_response(filename, header, rows):
    buffer = io.StringIO()
    writer = csv.writer(buffer)
    writer.writerow(header)
    writer.writerows(rows)
    return Response(
        buffer.getvalue(),
        mimetype="text/csv",
        headers={"Content-Disposition": f"attachment; filename={filename}"},
    )


@app.get("/api/export/sessions.csv")
def export_sessions():
    with get_db() as connection:
        rows = session_rows(connection)
    header = [
        "device_id", "session_id", "mode", "samples", "batches", "samples_per_batch", "bytes",
        "raw_bytes", "compression_ratio",
        "avg_accuracy_m", "avg_latency_s", "max_latency_s", "first_captured", "last_captured",
    ]
    return csv_response(
        "eco_track_server_sessions.csv",
        header,
        [
            [
                r["device_id"], r["session_id"], r["mode"], r["samples"], r["batches"],
                r["samples_per_batch"], r["bytes"], r["raw_bytes"], r["compression_ratio"],
                r["avg_accuracy"], r["avg_latency_s"],
                r["max_latency_s"], iso(r["first_captured"]), iso(r["last_captured"]),
            ]
            for r in rows
        ],
    )


@app.get("/api/export/samples.csv")
def export_samples():
    columns = [
        "batch_id", "device_id", "session_id", "mode", "provider", "latitude", "longitude",
        "accuracy", "altitude", "speed", "captured_at", "received_ms",
    ]
    with get_db() as connection:
        rows = connection.execute(f"SELECT {', '.join(columns)} FROM samples ORDER BY id").fetchall()
    return csv_response("eco_track_server_samples.csv", columns, [list(row) for row in rows])


if __name__ == "__main__":
    if "--reset" in sys.argv and os.path.exists(DB_PATH):
        os.remove(DB_PATH)
        print(f"Đã xoá dữ liệu cũ: {DB_PATH}")
    init_db()
    app.run(host="0.0.0.0", port=8080)
