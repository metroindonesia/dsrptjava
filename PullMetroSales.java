import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * PullMetroSales.java - Tarik sales Metro langsung dari Informix via JDBC (tanpa ODBC)
 * dan bangun Metro Daily Sales Dashboard.html + Metro Daily Sales - Viewer.html.
 *
 * Kompatibel dengan Java 25 (serta Java 17+).
 * Membutuhkan Informix JDBC driver (ifxjdbc.jar) di classpath saat runtime.
 */
public class PullMetroSales {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern Q_FILE_RX = Pattern.compile("^q[1-4]_\\d{4}\\.csv$");
    private static final Pattern TARGET_FILE_RX = Pattern.compile("^target_\\d{4}\\.csv$");

    private final Path baseDir;
    private final Path logFile;
    private final Path statusFile;
    private final String jdbcUrl;
    private final String jdbcUser;
    private final String jdbcPassword;

    public PullMetroSales(Path baseDir, String jdbcUrl, String jdbcUser, String jdbcPassword) {
        this.baseDir = baseDir;
        this.logFile = baseDir.resolve("pull_log.txt");
        this.statusFile = baseDir.resolve("pull_status.txt");
        this.jdbcUrl = jdbcUrl;
        this.jdbcUser = jdbcUser;
        this.jdbcPassword = jdbcPassword;
    }

    public static void main(String[] args) {
        String fromArg = null;
        String toArg = null;
        String outFileArg = null;
        String urlArg = null;
        String userArg = null;
        String passArg = null;
        boolean weeklyOnly = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--from" -> fromArg = nextArg(args, ++i, "--from");
                case "--to" -> toArg = nextArg(args, ++i, "--to");
                case "--out" -> outFileArg = nextArg(args, ++i, "--out");
                case "--url" -> urlArg = nextArg(args, ++i, "--url");
                case "--user" -> userArg = nextArg(args, ++i, "--user");
                case "--password" -> passArg = nextArg(args, ++i, "--password");
                case "--weekly-only" -> weeklyOnly = true;
                case "--help", "-h" -> {
                    printHelp();
                    return;
                }
                default -> {
                    System.err.println("Argumen tidak dikenal: " + args[i]);
                    printHelp();
                    System.exit(1);
                }
            }
        }

        Path baseDir = Paths.get("").toAbsolutePath().normalize();
        Properties cfg = loadConfig(baseDir.resolve("ifx_config.properties"));

        String url = firstNonBlank(urlArg, System.getenv("IFX_JDBC_URL"), cfg.getProperty("jdbc.url"));
        String user = firstNonBlank(userArg, System.getenv("IFX_USER"), cfg.getProperty("jdbc.user"));
        String pass = firstNonBlank(passArg, System.getenv("IFX_PASSWORD"), cfg.getProperty("jdbc.password"));

        if (url == null || url.isBlank()) {
            System.err.println("ERROR: JDBC URL belum diatur. Isi ifx_config.properties, env IFX_JDBC_URL, atau --url.");
            System.exit(1);
        }

        PullMetroSales app = new PullMetroSales(baseDir, url, user, pass);
        app.run(fromArg, toArg, outFileArg, weeklyOnly);
    }

    private void run(String fromArg, String toArg, String outFileArg, boolean weeklyOnly) {
        try {
            if (weeklyOnly) {
                LocalDate yesterday = LocalDate.now().minusDays(1);
                Path qf = baseDir.resolve(qName(yesterday) + ".csv");
                String maxd = readMaxDateFromQuarterCsv(qf);
                pullWeeklyDetail(maxd);
                writeStatus("OK " + nowTs() + " tgl_max=" + maxd);
                try {
                    buildViewer();
                } catch (Exception e) {
                    log("GAGAL  viewer  " + e.getMessage());
                }
                return;
            }

            String maxd;
            boolean hasRange = (fromArg != null && toArg != null);
            if (hasRange) {
                LocalDate a = LocalDate.parse(fromArg, DATE_FMT);
                LocalDate b = LocalDate.parse(toArg, DATE_FMT);
                String outName = (outFileArg != null && !outFileArg.isBlank()) ? outFileArg : (qName(a) + ".csv");
                maxd = pullQuarter(a, b, baseDir.resolve(outName));
            } else {
                LocalDate yesterday = LocalDate.now().minusDays(1);
                LocalDate qs = quarterStart(yesterday);
                maxd = pullQuarter(qs, yesterday, baseDir.resolve(qName(yesterday) + ".csv"));
                if (ChronoUnit.DAYS.between(qs, yesterday) < 10) {
                    LocalDate pqEnd = qs.minusDays(1);
                    LocalDate pqs = quarterStart(pqEnd);
                    pullQuarter(pqs, pqEnd, baseDir.resolve(qName(pqEnd) + ".csv"));
                }
            }

            if (!hasRange) {
                try { pullDetail(maxd); } catch (Exception e) { log("GAGAL  detail_mtd_ytd.csv  " + e.getMessage()); }
                try { pullChDetail(maxd); } catch (Exception e) { log("GAGAL  ch_detail.csv  " + e.getMessage()); }
                try { pullDisc(maxd); } catch (Exception e) { log("GAGAL  disc_mix.csv  " + e.getMessage()); }
                try { pullWeeklyDetail(maxd); } catch (Exception e) { log("GAGAL  weekly_detail.csv  " + e.getMessage()); }
            }

            if (hasRange && Files.exists(statusFile)) {
                String oldStatus = Files.readString(statusFile, StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("tgl_max=(\\d{4}-\\d{2}-\\d{2})").matcher(oldStatus);
                if (m.find() && m.group(1).compareTo(maxd) > 0) {
                    maxd = m.group(1);
                }
            }

            writeStatus("OK " + nowTs() + " tgl_max=" + maxd);
            try {
                buildViewer();
            } catch (Exception e) {
                log("GAGAL  viewer  " + e.getMessage());
            }
        } catch (Exception e) {
            log("GAGAL  " + e.getMessage());
            try {
                writeStatus("GAGAL " + nowTs() + " " + e.getMessage());
            } catch (IOException ignored) {
            }
            System.exit(1);
        }
    }

    private Connection openConnection() throws SQLException {
        DriverManager.setLoginTimeout(60);
        if (jdbcUser != null && !jdbcUser.isBlank()) {
            return DriverManager.getConnection(jdbcUrl, jdbcUser, jdbcPassword == null ? "" : jdbcPassword);
        }
        return DriverManager.getConnection(jdbcUrl);
    }

    private String pullQuarter(LocalDate a, LocalDate b, Path outPath) throws Exception {
        Instant t0 = Instant.now();
        String sql = """
            SELECT d.tgl, d.branch_abbr, d.ctg_name, d.flag_mesin,
                   SUM(d.netsale) AS netsale, SUM(d.nslv) AS nslv, SUM(d.gm_val) AS gm
            FROM ptmrm.dpcs_mgn d, branch b
            WHERE d.tgl BETWEEN ? AND ?
              AND d.class_no < '9000' AND d.store_no <> 'FD' AND d.store_no = b.branch_no
            GROUP BY 1, 2, 3, 4
            """;

        List<String> rows = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        String maxd = "";

        try (Connection cn = openConnection();
             PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setQueryTimeout(1800);
            ps.setDate(1, Date.valueOf(a));
            ps.setDate(2, Date.valueOf(b));
            try (ResultSet rd = ps.executeQuery()) {
                while (rd.next()) {
                    String tgl = rd.getDate("tgl").toLocalDate().format(DATE_FMT);
                    String st = cleanStr(rd.getString("branch_abbr"));
                    String kat = cleanStr(rd.getString("ctg_name"));
                    String fm = rd.getString("flag_mesin");
                    String ch = (fm == null || fm.trim().isEmpty()) ? "TIDAK TERISI" : fm.trim();
                    BigDecimal ns = getDecimal(rd, "netsale");
                    BigDecimal nv = getDecimal(rd, "nslv");
                    BigDecimal gm = getDecimal(rd, "gm");

                    rows.add(String.join(",", tgl, st, kat, ch, round0(ns), round0(nv), round0(gm)));
                    sum = sum.add(ns);
                    if (tgl.compareTo(maxd) > 0) {
                        maxd = tgl;
                    }
                }
            }
        }

        if (rows.isEmpty()) {
            throw new IllegalStateException("Query " + a + ".." + b + " tidak mengembalikan data");
        }

        Collections.sort(rows);
        List<String> out = new ArrayList<>(rows.size() + 1);
        out.add("tgl,store,kategori,channel,netsale,nslv,gm");
        out.addAll(rows);
        writeLinesAtomic(outPath, out);

        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  %s  %s..%s  baris=%d  tgl_max=%s  netsale=%,.0f  %ds",
                outPath.getFileName(), a, b, rows.size(), maxd, sum.doubleValue(), secs));
        return maxd;
    }

    private void pullDetail(String asofStr) throws Exception {
        Instant t0 = Instant.now();
        LocalDate as = LocalDate.parse(asofStr, DATE_FMT);
        LocalDate mF = as.withDayOfMonth(1);
        LocalDate yF = as.withDayOfYear(1);
        LocalDate asL = as.minusYears(1);
        LocalDate mFL = mF.minusYears(1);
        LocalDate yFL = yF.minusYears(1);
        LocalDate rw = as.minusDays(364);

        LocalDate[] params = {
            mF, as, mF, as, mF, as, mFL, asL,
            yF, as, yF, as, yF, as, yFL, asL,
            as, as, rw, rw,
            yF, as, yFL, asL, rw, rw
        };

        String sql = """
            SELECT d.branch_abbr, d.ctg_name, d.dept_name, d.class_name,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS mtd_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.gm_val  ELSE 0 END) AS mtd_gm,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.nslv    ELSE 0 END) AS mtd_nslv,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS mtdly_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS ytd_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.gm_val  ELSE 0 END) AS ytd_gm,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.nslv    ELSE 0 END) AS ytd_nslv,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS ytdly_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS day_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS rtlwk_ns
            FROM ptmrm.dpcs_mgn d, branch b
            WHERE (d.tgl BETWEEN ? AND ? OR d.tgl BETWEEN ? AND ? OR d.tgl BETWEEN ? AND ?)
              AND d.class_no < '9000' AND d.store_no <> 'FD' AND d.store_no = b.branch_no
            GROUP BY 1, 2, 3, 4
            """;

        String[] numCols = {"mtd_ns", "mtd_gm", "mtd_nslv", "mtdly_ns", "ytd_ns", "ytd_gm", "ytd_nslv", "ytdly_ns", "day_ns", "rtlwk_ns"};
        List<String> rows = new ArrayList<>();

        try (Connection cn = openConnection();
             PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setQueryTimeout(1800);
            for (int i = 0; i < params.length; i++) {
                ps.setDate(i + 1, Date.valueOf(params[i]));
            }
            try (ResultSet rd = ps.executeQuery()) {
                while (rd.next()) {
                    List<String> cols = new ArrayList<>(15);
                    cols.add(asofStr);
                    cols.add(cleanStr(rd.getString("branch_abbr")));
                    cols.add(cleanStr(rd.getString("ctg_name")));
                    cols.add(cleanStr(rd.getString("dept_name")));
                    cols.add(cleanStr(rd.getString("class_name")));
                    for (String c : numCols) {
                        cols.add(round0(getDecimal(rd, c)));
                    }
                    rows.add(String.join(",", cols));
                }
            }
        }

        Collections.sort(rows);
        List<String> out = new ArrayList<>(rows.size() + 1);
        out.add("asof,store,kategori,dept,class," + String.join(",", numCols));
        out.addAll(rows);
        writeLinesAtomic(baseDir.resolve("detail_mtd_ytd.csv"), out);

        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  detail_mtd_ytd.csv  asof=%s  baris=%d  %ds", asofStr, rows.size(), secs));
    }

    /**
     * Penjualan per toko x kategori x dept x class x channel (flag_mesin) untuk
     * hari terakhir, hari retail LY (H-364), MTD, MTD LY, YTD, YTD LY.
     * Dipakai tabel "Per toko per channel" (Harian/MTD/YTD) dan drill-down-nya.
     */
    private void pullChDetail(String asofStr) throws Exception {
        Instant t0 = Instant.now();
        LocalDate as = LocalDate.parse(asofStr, DATE_FMT);
        LocalDate mF = as.withDayOfMonth(1);
        LocalDate yF = as.withDayOfYear(1);
        LocalDate asL = as.minusYears(1);
        LocalDate mFL = mF.minusYears(1);
        LocalDate yFL = yF.minusYears(1);
        LocalDate rw = as.minusDays(364);

        LocalDate[] params = {
            as, as, rw, rw, mF, as, mFL, asL, yF, as, yFL, asL,
            yF, as, yFL, asL, rw, rw
        };

        String sql = """
            SELECT d.branch_abbr, d.ctg_name, d.dept_name, d.class_name, d.flag_mesin,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS day_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS rtlwk_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS mtd_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS mtdly_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS ytd_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS ytdly_ns
            FROM ptmrm.dpcs_mgn d, branch b
            WHERE (d.tgl BETWEEN ? AND ? OR d.tgl BETWEEN ? AND ? OR d.tgl BETWEEN ? AND ?)
              AND d.class_no < '9000' AND d.store_no <> 'FD' AND d.store_no = b.branch_no
            GROUP BY 1, 2, 3, 4, 5
            """;

        String[] numCols = {"day_ns", "rtlwk_ns", "mtd_ns", "mtdly_ns", "ytd_ns", "ytdly_ns"};
        List<String> rows = new ArrayList<>();

        try (Connection cn = openConnection();
             PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setQueryTimeout(1800);
            for (int i = 0; i < params.length; i++) {
                ps.setDate(i + 1, Date.valueOf(params[i]));
            }
            try (ResultSet rd = ps.executeQuery()) {
                while (rd.next()) {
                    List<String> nums = new ArrayList<>(numCols.length);
                    boolean allZero = true;
                    for (String c : numCols) {
                        String v = round0(getDecimal(rd, c));
                        if (!v.equals("0")) allZero = false;
                        nums.add(v);
                    }
                    if (allZero) continue;
                    String ch = cleanStr(rd.getString("flag_mesin"));
                    if (ch.isEmpty()) ch = "TIDAK TERISI";
                    List<String> cols = new ArrayList<>(12);
                    cols.add(asofStr);
                    cols.add(cleanStr(rd.getString("branch_abbr")));
                    cols.add(cleanStr(rd.getString("ctg_name")));
                    cols.add(cleanStr(rd.getString("dept_name")));
                    cols.add(cleanStr(rd.getString("class_name")));
                    cols.add(ch);
                    cols.addAll(nums);
                    rows.add(String.join(",", cols));
                }
            }
        }

        Collections.sort(rows);
        List<String> out = new ArrayList<>(rows.size() + 1);
        out.add("asof,store,kategori,dept,class,channel," + String.join(",", numCols));
        out.addAll(rows);
        writeLinesAtomic(baseDir.resolve("ch_detail.csv"), out);

        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  ch_detail.csv  asof=%s  baris=%d  %ds", asofStr, rows.size(), secs));
    }

    private void pullDisc(String asofStr) throws Exception {
        Instant t0 = Instant.now();
        LocalDate as = LocalDate.parse(asofStr, DATE_FMT);
        LocalDate yF = as.withDayOfYear(1);
        LocalDate l30 = as.minusDays(29);
        LocalDate l60 = as.minusDays(59);
        LocalDate l90 = as.minusDays(89);
        LocalDate lo = l90.isBefore(yF) ? l90 : yF;

        LocalDate[] params = {
            l30, as, l60, as, l90, as, yF, as,
            l30, as, l60, as, l90, as, yF, as,
            l30, as, l60, as, l90, as, yF, as,
            lo, as
        };

        String sql = """
            SELECT d.branch_abbr, d.ctg_name, d.dept_name, d.class_name,
              CASE WHEN d.percent_d IS NULL THEN 'Null'
                   WHEN d.percent_d = 0 THEN '0'
                   WHEN d.percent_d <= 20 THEN '1-20'
                   WHEN d.percent_d < 30 THEN '21-29'
                   WHEN d.percent_d < 40 THEN '30-39'
                   WHEN d.percent_d < 50 THEN '40-49'
                   WHEN d.percent_d < 60 THEN '50-59'
                   WHEN d.percent_d < 70 THEN '60-69'
                   WHEN d.percent_d < 80 THEN '70-79'
                   ELSE '80-100' END AS disc,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS l30_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS l60_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS l90_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.netsale ELSE 0 END) AS ytd_ns,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.gm_val ELSE 0 END) AS l30_gm,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.gm_val ELSE 0 END) AS l60_gm,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.gm_val ELSE 0 END) AS l90_gm,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.gm_val ELSE 0 END) AS ytd_gm,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.nslv ELSE 0 END) AS l30_nv,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.nslv ELSE 0 END) AS l60_nv,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.nslv ELSE 0 END) AS l90_nv,
              SUM(CASE WHEN d.tgl BETWEEN ? AND ? THEN d.nslv ELSE 0 END) AS ytd_nv
            FROM ptmrm.dpcs_mgn d, branch b
            WHERE d.tgl BETWEEN ? AND ?
              AND d.class_no < '9000' AND d.store_no <> 'FD' AND d.store_no = b.branch_no
            GROUP BY 1, 2, 3, 4, 5
            """;

        String[] numCols = {"l30_ns", "l60_ns", "l90_ns", "ytd_ns", "l30_gm", "l60_gm", "l90_gm", "ytd_gm", "l30_nv", "l60_nv", "l90_nv", "ytd_nv"};
        List<String> rows = new ArrayList<>();

        try (Connection cn = openConnection();
             PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setQueryTimeout(1800);
            for (int i = 0; i < params.length; i++) {
                ps.setDate(i + 1, Date.valueOf(params[i]));
            }
            try (ResultSet rd = ps.executeQuery()) {
                while (rd.next()) {
                    List<String> cols = new ArrayList<>(18);
                    cols.add(asofStr);
                    cols.add(cleanStr(rd.getString("branch_abbr")));
                    cols.add(cleanStr(rd.getString("ctg_name")));
                    cols.add(cleanStr(rd.getString("dept_name")));
                    cols.add(cleanStr(rd.getString("class_name")));
                    cols.add(cleanStr(rd.getString("disc")));
                    for (String c : numCols) {
                        cols.add(round0(getDecimal(rd, c)));
                    }
                    rows.add(String.join(",", cols));
                }
            }
        }

        Collections.sort(rows);
        List<String> out = new ArrayList<>(rows.size() + 1);
        out.add("asof,store,kategori,dept,class,disc," + String.join(",", numCols));
        out.addAll(rows);
        writeLinesAtomic(baseDir.resolve("disc_mix.csv"), out);

        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  disc_mix.csv  asof=%s  baris=%d  %ds", asofStr, rows.size(), secs));
    }

    private void pullWeeklyDetail(String asofStr) throws Exception {
        Instant t0 = Instant.now();
        LocalDate as = LocalDate.parse(asofStr, DATE_FMT);
        LocalDate curMon = mondayOf(as);
        long curDays = ChronoUnit.DAYS.between(curMon, as);
        LocalDate start = curMon.minusDays(35);
        LocalDate tyFrom = start.minusDays(7);
        LocalDate tyTo = as;
        LocalDate lyFrom = start.minusDays(364);
        LocalDate lyTo = as.minusDays(364);

        String sql = """
            SELECT d.tgl, d.branch_abbr, d.ctg_name, d.dept_name, d.class_name,
                   SUM(d.netsale) AS ns, SUM(d.nslv) AS nslv, SUM(d.gm_val) AS gm
            FROM ptmrm.dpcs_mgn d, branch b
            WHERE (d.tgl BETWEEN ? AND ? OR d.tgl BETWEEN ? AND ?)
              AND d.class_no < '9000' AND d.store_no <> 'FD' AND d.store_no = b.branch_no
            GROUP BY 1, 2, 3, 4, 5
            """;

        Map<String, double[]> agg = new TreeMap<>();

        try (Connection cn = openConnection();
             PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setQueryTimeout(1800);
            ps.setDate(1, Date.valueOf(tyFrom));
            ps.setDate(2, Date.valueOf(tyTo));
            ps.setDate(3, Date.valueOf(lyFrom));
            ps.setDate(4, Date.valueOf(lyTo));
            try (ResultSet rd = ps.executeQuery()) {
                while (rd.next()) {
                    LocalDate d = rd.getDate("tgl").toLocalDate();
                    String txt = String.join(",",
                            cleanStr(rd.getString("branch_abbr")),
                            cleanStr(rd.getString("ctg_name")),
                            cleanStr(rd.getString("dept_name")),
                            cleanStr(rd.getString("class_name")));
                    double ns = getDouble(rd, "ns");
                    double nv = getDouble(rd, "nslv");
                    double gm = getDouble(rd, "gm");

                    if (!d.isBefore(tyFrom) && !d.isAfter(tyTo)) {
                        LocalDate wm = mondayOf(d);
                        if (!wm.isBefore(start)) {
                            addAgg(agg, wm, txt, 0, ns, nv, gm);
                        }
                        LocalDate nm = wm.plusDays(7);
                        long dow = ChronoUnit.DAYS.between(wm, d);
                        if (!nm.isBefore(start) && !nm.isAfter(curMon) && (!nm.equals(curMon) || dow <= curDays)) {
                            addAgg(agg, nm, txt, 2, ns, nv, gm);
                        }
                    } else {
                        LocalDate td = d.plusDays(364);
                        LocalDate wm = mondayOf(td);
                        if (!wm.isBefore(start) && !td.isAfter(as)) {
                            addAgg(agg, wm, txt, 1, ns, nv, gm);
                        }
                    }
                }
            }
        }

        List<String> rows = new ArrayList<>();
        for (Map.Entry<String, double[]> entry : agg.entrySet()) {
            double[] a = entry.getValue();
            if (a[0] == 0.0 && a[3] == 0.0 && a[4] == 0.0) {
                continue;
            }
            rows.add(entry.getKey() + ","
                    + Math.round(a[0] / 1000.0) + ","
                    + Math.round(a[1] / 1000.0) + ","
                    + Math.round(a[2] / 1000.0) + ","
                    + Math.round(a[3] / 1000.0) + ","
                    + Math.round(a[4] / 1000.0));
        }

        List<String> out = new ArrayList<>(rows.size() + 1);
        out.add("week,store,kategori,dept,class,ns_k,nslv_k,gm_k,ly_k,lw_k");
        out.addAll(rows);
        writeLinesAtomic(baseDir.resolve("weekly_detail.csv"), out);

        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  weekly_detail.csv  minggu %s..%s  baris=%d  %ds", start, curMon, rows.size(), secs));
    }

    private void buildViewer() throws IOException {
        Path tpl = baseDir.resolve("viewer_template.html");
        if (!Files.exists(tpl)) {
            return;
        }
        Instant t0 = Instant.now();

        Map<String, String> files = new LinkedHashMap<>();
        try (Stream<Path> stream = Files.list(baseDir)) {
            List<Path> candidates = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> isBundleFile(p.getFileName().toString()))
                    .sorted()
                    .toList();
            for (Path p : candidates) {
                files.put(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8));
            }
        }

        String pullTxt = Files.exists(statusFile)
                ? Files.readString(statusFile, StandardCharsets.UTF_8).trim()
                : "";

        String json = buildBundleJson(files, pullTxt);
        String tplText = Files.readString(tpl, StandardCharsets.UTF_8);
        String viewerHtml = tplText.replace("/*__BUNDLE__*/null", json);

        String viewerName = "metro-dsr-viewer.html";
        List<Path> targets = new ArrayList<>();
        targets.add(baseDir);

        Path cfg = baseDir.resolve("viewer_target.txt");
        if (Files.exists(cfg)) {
            for (String line : Files.readAllLines(cfg, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    Path dir = Paths.get(trimmed);
                    if (Files.isDirectory(dir)) {
                        targets.add(dir);
                    }
                }
            }
        }

        for (Path dir : targets) {
            writeStringAtomic(dir.resolve(viewerName), viewerHtml);
        }

        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  viewer  %d folder  %.1f MB  %ds",
                targets.size(), viewerHtml.getBytes(StandardCharsets.UTF_8).length / (1024.0 * 1024.0), secs));

        buildStoreViewers(files, pullTxt, tplText);
    }

    /**
     * Viewer per toko: toko/<KODE>/metro-dsr-viewer.html, hanya berisi data toko itu
     * (sales, LY, target, detail, channel, diskon, weekly). Dipakai untuk login user toko:
     * web server mengizinkan user toko hanya membuka folder tokonya sendiri.
     * Toko = toko yang punya penjualan di file kuartal tahun terbaru.
     */
    private void buildStoreViewers(Map<String, String> files, String pullTxt, String tplText) throws IOException {
        Instant t0 = Instant.now();
        String latestYear = files.keySet().stream()
                .filter(n -> Q_FILE_RX.matcher(n).matches())
                .map(n -> n.substring(3, 7))
                .max(String::compareTo).orElse(null);
        if (latestYear == null) {
            return;
        }
        java.util.TreeSet<String> stores = new java.util.TreeSet<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            if (!Q_FILE_RX.matcher(e.getKey()).matches() || !e.getKey().endsWith(latestYear + ".csv")) {
                continue;
            }
            String[] lines = e.getValue().split("\\r?\\n");
            for (int i = 1; i < lines.length; i++) {
                String st = storeOf(lines[i]);
                if (!st.isEmpty()) {
                    stores.add(st);
                }
            }
        }
        Path root = baseDir.resolve("toko");
        long bytes = 0;
        for (String store : stores) {
            Map<String, String> f = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : files.entrySet()) {
                f.put(e.getKey(), filterByStore(e.getValue(), store));
            }
            String html = tplText.replace("/*__BUNDLE__*/null", buildBundleJson(f, pullTxt));
            Path dir = root.resolve(store);
            Files.createDirectories(dir);
            writeStringAtomic(dir.resolve("metro-dsr-viewer.html"), html);
            bytes += html.getBytes(StandardCharsets.UTF_8).length;
        }
        long secs = Duration.between(t0, Instant.now()).toSeconds();
        log(String.format("OK  viewer per toko  %d toko  %.1f MB  %ds", stores.size(), bytes / (1024.0 * 1024.0), secs));
    }

    /** Kolom ke-2 (store) dari satu baris CSV. */
    private static String storeOf(String line) {
        int a = line.indexOf(',');
        if (a < 0) {
            return "";
        }
        int b = line.indexOf(',', a + 1);
        return (b < 0 ? line.substring(a + 1) : line.substring(a + 1, b)).trim();
    }

    /** Header + baris milik toko itu saja. Target memakai kode MTIS untuk MTI. */
    private static String filterByStore(String text, String store) {
        String[] lines = text.split("\\r?\\n");
        StringBuilder sb = new StringBuilder(text.length() / 8 + 256);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0) {
                sb.append(line).append('\n');
                continue;
            }
            if (line.isEmpty()) {
                continue;
            }
            String st = storeOf(line);
            if (st.equals(store) || ("MTI".equals(store) && st.equals("MTIS"))) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private static boolean isBundleFile(String name) {
        return Q_FILE_RX.matcher(name).matches()
                || TARGET_FILE_RX.matcher(name).matches()
                || name.equals("detail_mtd_ytd.csv")
                || name.equals("ch_detail.csv")
                || name.equals("disc_mix.csv")
                || name.equals("weekly_detail.csv");
    }

    private static String buildBundleJson(Map<String, String> files, String pullTxt) {
        StringBuilder sb = new StringBuilder(1024 * 1024);
        sb.append("{\"files\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : files.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            appendJsonString(sb, e.getKey());
            sb.append(':');
            appendJsonString(sb, e.getValue());
        }
        sb.append("},\"pull\":");
        appendJsonString(sb, pullTxt);
        sb.append('}');
        return sb.toString();
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static void addAgg(Map<String, double[]> agg, LocalDate weekMon, String txt, int mode, double ns, double nv, double gm) {
        String key = weekMon.format(DATE_FMT) + "," + txt;
        double[] a = agg.computeIfAbsent(key, k -> new double[5]);
        if (mode == 0) {
            a[0] += ns;
            a[1] += nv;
            a[2] += gm;
        } else if (mode == 1) {
            a[3] += ns;
        } else {
            a[4] += ns;
        }
    }

    private static LocalDate mondayOf(LocalDate d) {
        int shift = (d.getDayOfWeek().getValue() - DayOfWeek.MONDAY.getValue() + 7) % 7;
        return d.minusDays(shift);
    }

    private static LocalDate quarterStart(LocalDate d) {
        int m = ((d.getMonthValue() - 1) / 3) * 3 + 1;
        return LocalDate.of(d.getYear(), m, 1);
    }

    private static String qName(LocalDate d) {
        int q = ((d.getMonthValue() - 1) / 3) + 1;
        return "q" + q + "_" + d.getYear();
    }

    private static String readMaxDateFromQuarterCsv(Path qf) throws IOException {
        List<String> lines = Files.readAllLines(qf, StandardCharsets.UTF_8);
        String maxd = "";
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            int comma = line.indexOf(',');
            if (comma > 0) {
                String d = line.substring(0, comma);
                if (d.compareTo(maxd) > 0) {
                    maxd = d;
                }
            }
        }
        return maxd;
    }

    private static String cleanStr(String s) {
        return s == null ? "" : s.trim().replace(',', ' ');
    }

    private static BigDecimal getDecimal(ResultSet rd, String col) throws SQLException {
        BigDecimal v = rd.getBigDecimal(col);
        return v == null ? BigDecimal.ZERO : v;
    }

    private static double getDouble(ResultSet rd, String col) throws SQLException {
        BigDecimal v = rd.getBigDecimal(col);
        return v == null ? 0.0 : v.doubleValue();
    }

    private static String round0(BigDecimal v) {
        return v.setScale(0, RoundingMode.HALF_UP).toPlainString();
    }

    private void writeLinesAtomic(Path target, List<String> lines) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, lines, StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void writeStringAtomic(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void writeStatus(String text) throws IOException {
        Files.writeString(statusFile, text + System.lineSeparator(), StandardCharsets.UTF_8);
    }

    private void log(String msg) {
        String line = nowTs() + "  " + msg;
        System.out.println(line);
        try {
            Files.writeString(logFile, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }

    private static String nowTs() {
        return LocalDateTime.now().format(TS_FMT);
    }

    private static Properties loadConfig(Path path) {
        Properties p = new Properties();
        if (Files.exists(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                p.load(in);
            } catch (IOException e) {
                System.err.println("Peringatan: gagal membaca " + path + ": " + e.getMessage());
            }
        }
        return p;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static String nextArg(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException("Argumen " + flag + " membutuhkan nilai.");
        }
        return args[idx];
    }

    private static void printHelp() {
        System.out.println("""
            Pemakaian:
              java -cp ".:ifxjdbc.jar" PullMetroSales.java [opsi]

            Opsi:
              --from YYYY-MM-DD   Tanggal awal tarik histori
              --to   YYYY-MM-DD   Tanggal akhir tarik histori
              --out  FILE.csv     Nama file output khusus (opsional, untuk --from/--to)
              --weekly-only       Hanya tarik weekly_detail.csv & rebuild HTML
              --url  JDBC_URL     Override JDBC URL Informix
              --user USERNAME     Override user database
              --password PASS     Override password database
              -h, --help          Tampilkan bantuan ini
            """);
    }
}
