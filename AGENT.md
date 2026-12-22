# AGENT.md

This file provides guidance for AI coding assistants working on the **Metro Daily Sales Dashboard (`dsrptjava`)** repository.

---

## 1. Project Overview

This project pulls daily, MTD/YTD, discount-mix, and weekly sales data from an **IBM Informix** database (`gcp_metro`) and generates standalone, self-contained HTML dashboards for internal viewing.

- **Primary implementation:** `PullMetroSales.java` (cross-platform Java 17+ / Java 25 LTS, launched directly as a single-file source program without Maven or Gradle).
- **Legacy / Windows-only implementation:** `Pull-MetroSales.ps1` (PowerShell + ODBC).
- **Database driver:** `ifxjdbc.jar` (IBM Informix JDBC driver, expected in the project root or via `IFX_JDBC_JAR`).

---

## 2. Repository Structure

| File | Purpose |
|---|---|
| `PullMetroSales.java` | Main Java ETL & HTML dashboard builder. |
| `Pull-MetroSales.ps1` | Legacy PowerShell + ODBC data puller (Windows). |
| `tarik_data_metro.bat` | Windows wrapper to run `PullMetroSales.java` and open the dashboard. |
| `tarik_data_metro.sh` | Linux/macOS wrapper to run `PullMetroSales.java`. |
| `dashboard_template.html` | HTML template for the owner/full dashboard. |
| `viewer_template.html` | HTML template for the read-only team viewer. |
| `Metro Daily Sales Dashboard.html` | Generated owner dashboard output. |
| `metro-dsr-viewer.html` / `Metro Daily Sales - Viewer.html` | Generated read-only viewer output (copied to `viewer_target.txt` path if configured). |
| `ifx_config.example.properties` | Example JDBC configuration (`jdbc.url`, `jdbc.user`, `jdbc.password`). |
| `ifx_config.properties` | Local JDBC credentials (**gitignored — never commit**). |
| `viewer_target.example.txt` | Example target path file for copying the viewer HTML. |
| `q[1-4]_YYYY.csv`, `detail_mtd_ytd.csv`, `ch_detail.csv`, `disc_mix.csv`, `weekly_detail.csv`, `target_YYYY.csv` | Generated/input CSV datasets (**gitignored**). |
| `pull_log.txt`, `pull_status.txt` | Execution log and last-run status (`OK ...` or `GAGAL ...`). |
| `README.md`, `PUBLISH.md` | User-facing setup, CLI usage, and web server publishing docs (in Indonesian). |

---

## 3. Running & Testing

There is no Maven/Gradle build step. `PullMetroSales.java` is executed directly with `java` (JDK 17+):

### Windows (PowerShell / CMD)
```powershell
# Normal pull (current quarter up to H-1 + detail + weekly + build HTML)
java -cp ".;ifxjdbc.jar" PullMetroSales.java

# Or via wrapper
.\tarik_data_metro.bat
```

### Linux / macOS
```bash
java -cp ".:ifxjdbc.jar" PullMetroSales.java
# Or via wrapper
./tarik_data_metro.sh
```

### Common CLI Flags
- `--from YYYY-MM-DD --to YYYY-MM-DD` — Pull historical range.
- `--out FILE.csv` — Custom CSV output filename for historical pulls.
- `--weekly-only` — Only pull `weekly_detail.csv` and rebuild HTML dashboards.
- `--url`, `--user`, `--password` — Override `ifx_config.properties` / `IFX_*` env vars.
- `-h`, `--help` — Show CLI help.

### Verification
- To verify Java syntax/compilation without a live Informix connection, run:
  ```powershell
  javac -cp ".;ifxjdbc.jar" -d $env:TEMP PullMetroSales.java
  ```
- Runtime status and errors are written to `pull_status.txt` and `pull_log.txt`.

---

## 4. Development Guidelines

1. **Keep `PullMetroSales.java` self-contained:** Do not introduce external build tools (Maven/Gradle) or third-party JAR dependencies beyond `ifxjdbc.jar` unless explicitly requested. Maintain compatibility with **Java 17+**.
2. **Cross-platform paths & classpath:** Always use `java.nio.file.Path` and platform-neutral file handling in `PullMetroSales.java`. Remember `;` vs `:` classpath separators in `.bat` vs `.sh` scripts.
3. **HTML Templates:** `dashboard_template.html` and `viewer_template.html` are large, self-contained templates. When modifying dashboard UI or data injection, ensure placeholders expected by `PullMetroSales.java` remain intact in both templates.
4. **Security & Secrets:** Never commit `ifx_config.properties`, `ifx_cred.xml`, `*.csv`, or any database credentials.
5. **Documentation:** `README.md` and `PUBLISH.md` are written in Indonesian; keep them updated if CLI flags, output filenames, or setup steps change.
