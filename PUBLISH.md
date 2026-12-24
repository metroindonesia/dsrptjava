# Panduan Publish Dashboard ke Web Server

Dokumen ini menjelaskan cara mem-publish **Metro Daily Sales - Viewer.html** ke web server internal agar tim dapat mengakses dashboard langsung melalui URL di browser tanpa perlu membuka file lokal atau folder share.

---

## 1. Alur Kerja di Server

```
[Cron / Task Scheduler]
        │  jalankan harian (misal 06:30 & 12:20)
        ▼
PullMetroSales.java  ──►  Metro Daily Sales - Viewer.html
                                    │
                                    ▼
                        Web Server (Nginx / Apache / IIS)
                                    │
                                    ▼
                        Browser User (http://...)
```

- Gunakan **`Metro Daily Sales - Viewer.html`** (bukan `Metro Daily Sales Dashboard.html`) karena versi Viewer bersifat *view-only* dan tidak menampilkan tombol Refresh folder lokal.
- Setiap kali penarikan data selesai, file HTML otomatis diperbarui. User cukup *reload* halaman di browser untuk melihat data terbaru.

---

## 2. Publish di Linux dengan Nginx

1. Pastikan folder project (misalnya `/opt/metro-dashboard`) memiliki `Metro Daily Sales - Viewer.html` hasil tarikan pertama.
2. Buat konfigurasi site Nginx (misal `/etc/nginx/sites-available/metro-dashboard`):

   ```nginx
   server {
       listen 80;
       server_name metro-dashboard.internal;

       root /opt/metro-dashboard;
       index "Metro Daily Sales - Viewer.html";

       # Opsional: aktifkan Basic Auth agar tidak sembarang orang bisa akses
       # auth_basic "Metro Sales Dashboard";
       # auth_basic_user_file /etc/nginx/.htpasswd;

       location / {
           try_files $uri $uri/ "/Metro Daily Sales - Viewer.html";
       }

       # Pastikan browser tidak men-cache HTML terlalu lama
       location ~* \.html$ {
           add_header Cache-Control "no-cache, must-revalidate";
       }
   }
   ```

3. Aktifkan konfigurasi dan reload Nginx:
   ```bash
   sudo ln -s /etc/nginx/sites-available/metro-dashboard /etc/nginx/sites-enabled/
   sudo nginx -t && sudo systemctl reload nginx
   ```

4. *(Opsional)* Buat user/password Basic Auth:
   ```bash
   sudo htpasswd -c /etc/nginx/.htpasswd nama_user
   ```
   Lalu hapus tanda `#` pada baris `auth_basic` di konfigurasi Nginx di atas dan reload Nginx.

---

## 3. Publish di Windows Server dengan IIS

1. Buka **IIS Manager** → klik kanan **Sites** → **Add Website**.
2. Isi:
   - **Site name:** `MetroDashboard`
   - **Physical path:** folder project (misal `D:\MetroDashboard`)
   - **Binding:** port `80` (atau `443` dengan SSL)
3. Di menu **Default Document**, tambahkan `Metro Daily Sales - Viewer.html` dan pindahkan ke urutan paling atas.
4. *(Opsional)* Di **Authentication**, nonaktifkan *Anonymous Authentication* dan aktifkan *Windows Authentication* agar hanya user domain kantor yang bisa mengakses.

---

## 4. Jadwal Update Otomatis di Server

### Linux (`cron`)
```cron
30 6,12 * * * /opt/metro-dashboard/tarik_data_metro.sh >> /opt/metro-dashboard/cron.log 2>&1
```

### Windows (Task Scheduler)
Daftarkan task yang menjalankan `D:\MetroDashboard\tarik_data_metro.bat` setiap hari jam `06:30` dan `12:20`.

---

## 5. Catatan Keamanan

- **Batasi akses jaringan:** Pastikan server hanya dapat diakses dari **LAN kantor atau VPN**, jangan dibuka langsung ke internet publik tanpa autentikasi.
- **Gunakan HTTPS** jika tersedia sertifikat SSL internal.
- **File sensitif:** Pastikan web server **tidak** mengizinkan directory listing dan jangan menaruh file konfigurasi/kredensial (`ifx_config.properties`, `ifx_cred.xml`) di folder yang bisa diakses publik jika tidak diperlukan, atau blokir akses ke file `.properties`, `.csv`, `.txt`, `.java`, `.ps1` di konfigurasi web server:
  ```nginx
  location ~* \.(properties|xml|csv|txt|java|ps1|sh|bat|cmd|log)$ {
      deny all;
  }
  ```

---

## Viewer per toko (login user toko)

Setiap tarikan data juga membuat satu viewer per toko:

```
toko/MBS/metro-dsr-viewer.html
toko/MPM/metro-dsr-viewer.html
...
```

File per toko **hanya berisi data toko itu** (sales, LY, target, detail kategori s.d. brand, channel, diskon, weekly). Data toko lain tidak ada di dalam file, jadi aman walaupun user membuka "View source".

Aturan akses yang diminta bisnis:
- **User toko (SM):** hanya boleh membuka `toko/<KODE_TOKO>/` miliknya.
- **User all-store (saat ini hanya Pak Fery, plus Pak Eddy):** boleh membuka viewer semua toko `metro-dsr-viewer.html`.
- **Regional:** belum dibuka (menunggu keputusan bisnis).

Contoh Nginx (Basic Auth, satu file password per toko):

```nginx
location = /metro-dsr-viewer.html { auth_basic "Metro DSR"; auth_basic_user_file /etc/nginx/dsr/all.htpasswd; }
location ~ ^/toko/([A-Z]+)/ {
    auth_basic "Metro DSR $1";
    auth_basic_user_file /etc/nginx/dsr/toko_$1.htpasswd;
}
```

Bisa juga memakai sistem login yang sudah ada di server, asalkan setiap user toko hanya diarahkan ke folder tokonya sendiri.
