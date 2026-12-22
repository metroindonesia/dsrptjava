# Metro Daily Sales Dashboard — Panduan Versi Java (Cross-Platform)

Panduan ini menjelaskan cara setup dan menjalankan `PullMetroSales.java` tanpa ODBC di **Windows**, **Linux**, dan **macOS**.

> Untuk versi PowerShell + ODBC bawaan Windows, lihat [README.md](README.md).

---

## 1. Prasyarat

1. **Java Development Kit (JDK) / JRE versi 17 atau lebih baru** (disarankan **Java 25 LTS**).
   Cek versi Java:
   ```bash
   java -version
   ```
2. **IBM Informix JDBC Driver (`ifxjdbc.jar`)** — letakkan di folder project ini.
3. **Akses jaringan** ke server Informix `gcp_metro` (LAN kantor atau VPN) beserta user database **read-only**.

---

## 2. Setup Koneksi Database

Salin file `ifx_config.example.properties` menjadi `ifx_config.properties` di folder project, lalu sesuaikan isinya:

```properties
jdbc.url=jdbc:informix-sqli://HOST_OR_IP:PORT/NAMA_DATABASE:INFORMIXSERVER=gcp_metro
jdbc.user=USER_READONLY
jdbc.password=PASSWORD
```

> **Alternatif (Environment Variable):** Anda juga bisa mengatur `IFX_JDBC_URL`, `IFX_USER`, dan `IFX_PASSWORD` di environment OS, atau mengirimkannya langsung lewat argumen `--url`, `--user`, `--password`.

---

## 3. Cara Menjalankan

> **Penting:** Pemisah classpath Java berbeda antar OS:
> - **Windows:** menggunakan titik koma (`;`) → `".;ifxjdbc.jar"`
> - **Linux & macOS:** menggunakan titik dua (`:`) → `".:ifxjdbc.jar"`

### A. Windows (PowerShell / CMD)

**Cara 1 — Menggunakan `tarik_data_metro.bat` (Direkomendasikan):**
- Double-click `tarik_data_metro.bat` untuk tarikan normal lalu otomatis membuka `Metro Daily Sales Dashboard.html`.
- Atau lewat CLI (CMD / PowerShell) dengan argumen:
  ```cmd
  tarik_data_metro.bat
  tarik_data_metro.bat --from 2026-01-01 --to 2026-03-31
  tarik_data_metro.bat --weekly-only
  ```

**Cara 2 — Langsung memanggil `java`:**
```powershell
# Tarikan normal (kuartal berjalan s.d. H-1 + detail + weekly + build HTML)
java -cp ".;ifxjdbc.jar" PullMetroSales.java

# Tarik histori per kuartal (sekali di awal)
java -cp ".;ifxjdbc.jar" PullMetroSales.java --from 2026-01-01 --to 2026-03-31
```

### B. Linux & macOS

**Cara 1 — Menggunakan `tarik_data_metro.sh` (Direkomendasikan):**
Beri izin eksekusi sekali:
```bash
chmod +x tarik_data_metro.sh
```
Lalu jalankan:
```bash
# Tarikan normal
./tarik_data_metro.sh

# Tarik histori per kuartal
./tarik_data_metro.sh --from 2026-01-01 --to 2026-03-31

# Hanya tarik weekly_detail.csv & rebuild HTML
./tarik_data_metro.sh --weekly-only
```

**Cara 2 — Langsung memanggil `java`:**
```bash
# Tarikan normal
java -cp ".:ifxjdbc.jar" PullMetroSales.java

# Tarik histori per kuartal
java -cp ".:ifxjdbc.jar" PullMetroSales.java --from 2026-01-01 --to 2026-03-31
```

---

## 4. Daftar Opsi CLI

| Opsi | Fungsi |
|---|---|
| `--from YYYY-MM-DD` | Tanggal awal tarik histori |
| `--to YYYY-MM-DD` | Tanggal akhir tarik histori |
| `--out FILE.csv` | Nama file CSV output khusus (opsional, untuk `--from`/`--to`) |
| `--weekly-only` | Hanya tarik `weekly_detail.csv` dan rebuild HTML |
| `--url JDBC_URL` | Override `jdbc.url` |
| `--user USERNAME` | Override `jdbc.user` |
| `--password PASS` | Override `jdbc.password` |
| `-h, --help` | Tampilkan bantuan |

---

## 5. Penjadwalan Otomatis

### Windows (Task Scheduler)
Buat task yang menjalankan:
- **Program:** `java`
- **Arguments:** `-cp ".;ifxjdbc.jar" PullMetroSales.java`
- **Start in:** `C:\path\ke\Metro_Daily_Sales_Dashboard`

### Linux & macOS (`cron`)
Buka `crontab -e` dan tambahkan jadwal (misal setiap hari jam `06:30` dan `12:20`):
```cron
30 6,12 * * * /path/ke/Metro_Daily_Sales_Dashboard/tarik_data_metro.sh >> /path/ke/Metro_Daily_Sales_Dashboard/cron.log 2>&1
```

---

## 6. Output & Cek Status

- **Dashboard Pemilik:** `Metro Daily Sales Dashboard.html` (buka langsung di browser).
- **Viewer Tim:** `Metro Daily Sales - Viewer.html` (otomatis disalin ke folder di `viewer_target.txt` jika ada).
- **Status & Log:** Cek `pull_status.txt` (`OK ... tgl_max=...` atau `GAGAL ...`) dan `pull_log.txt`.
