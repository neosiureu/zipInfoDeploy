package com.zipinfo.data.fetch;

import com.zipinfo.data.FileOps;
import com.zipinfo.data.clean.PyCsv;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * 받기 폴더 하나에 원문을 받는다(파이썬 수집기 cmd_run의 안쪽을 옮김, 3단계 설계 b판 3.1·3.2).
 * <ul>
 * <li>꼴: {@code raw/<api>/<코드>/<달>_p<쪽>.xml.gz}, 묶음을 다 받으면 {@code <달>.done}(받은 수). 오류 본문은 {@code errors/} 아래.</li>
 * <li>쪽마다 {@code manifest.csv} 한 줄(수집기처럼 줄끝 CRLF). 시도마다 하루 기록(CallLog)과 이 폴더의 {@code calls.log}에 한 줄.</li>
 * <li>이어받기: .done이 있는 묶음은 건너뛴다.</li>
 * <li>하루 상한(9,500)에 닿은 API의 묶음은 수집기처럼 건너뛰고(다른 API는 계속), 끝에 CAP으로 알린다.</li>
 * <li>멈춤: 일일 한도, 키 문제, 계속되는 초당 한도, 시간 상한, 다시 부르기를 다 하고도 오류로 끝난 묶음이 연속 K개
 *     (상대 보탬: 긴 장애에서 며칠씩 잠금을 쥐지 않게).</li>
 * <li>화면의 진행 줄에는 지역 코드를 내지 않는다(수집기는 냈다).</li>
 * </ul>
 */
public final class Fetcher {
    public static final List<String> MANIFEST_FIELDS = List.of("time", "api", "lawd_cd", "deal_ymd", "page", "status",
            "result_code", "total_count", "items", "wire_bytes", "body_bytes", "seconds", "note");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    public enum End { COMPLETE, QUOTA, AUTH, THROTTLE, CAP, OUTAGE, TIME, INCOMPLETE }

    public record Key(String api, String code, String ym) {}

    public static final class Stats {
        public long ok;
        public long zero;
        public long error;
        public long throttle;
        public long skipped;
        public long capped;
        public long wire;
        public final List<Key> failed = new ArrayList<>();
    }

    public record Options(long sleepMillis, int cap, int maxErrorRun, Instant deadline) {}

    private final Molit molit;
    private final CallLog calls;
    private final Path dir;
    private final Options opt;
    private final Molit.Sleeper sleeper;
    private final Clock clock;
    private final PrintStream log;
    public final Stats stats = new Stats();

    public Fetcher(Molit molit, CallLog calls, Path dir, Options opt, Molit.Sleeper sleeper, Clock clock, PrintStream log) {
        this.molit = molit;
        this.calls = calls;
        this.dir = dir;
        this.opt = opt;
        this.sleeper = sleeper;
        this.clock = clock;
        this.log = log;
    }

    public static List<Key> keys(List<String> apis, List<String> codes, List<String> months) {
        List<Key> out = new ArrayList<>();
        for (String a : apis) {
            for (String c : codes) {
                for (String ym : months) {
                    out.add(new Key(a, c, ym));
                }
            }
        }
        return out;
    }

    Path done(Key k) {
        return dir.resolve("raw").resolve(k.api()).resolve(k.code()).resolve(k.ym() + ".done");
    }

    Path page(Key k, int p) {
        return dir.resolve("raw").resolve(k.api()).resolve(k.code()).resolve(k.ym() + "_p" + p + ".xml.gz");
    }

    /** 아직 .done이 없는 묶음(같은 차례). */
    public List<Key> missing(List<Key> keys) {
        List<Key> out = new ArrayList<>();
        for (Key k : keys) {
            if (!Files.exists(done(k))) {
                out.add(k);
            }
        }
        return out;
    }

    /** 묶음 하나를 지운다(쪽과 .done). 받는 도중 totalCount가 바뀐 묶음을 다시 받을 때 쓴다. */
    public void forget(Key k) throws IOException {
        Path folder = done(k).getParent();
        if (!Files.isDirectory(folder)) {
            return;
        }
        try (var s = Files.list(folder)) {
            for (Path f : s.toList()) {
                String n = f.getFileName().toString();
                if (n.equals(k.ym() + ".done") || (n.startsWith(k.ym() + "_p") && n.endsWith(".xml.gz"))) {
                    FileOps.retry(() -> Files.delete(f));
                }
            }
        }
    }

    /** 묶음들을 차례로 받는다. 끝난 꼴을 낸다. COMPLETE면 이번에 다룬 묶음이 모두 .done이다. */
    public End fetch(List<Key> keys) throws IOException, InterruptedException {
        Files.createDirectories(dir);
        RawPacker.cleanStray(dir);
        int errorRun = 0;
        int n = 0;
        long started = System.nanoTime();
        for (Key k : keys) {
            n++;
            if (Files.exists(done(k))) {
                stats.skipped++;
                continue;
            }
            if (Instant.now(clock).isAfter(opt.deadline())) {
                return End.TIME;
            }
            if (calls.usedToday(k.api()) >= opt.cap()) {
                stats.capped++;
                continue;
            }
            int pageNo = 1;
            BigInteger got = BigInteger.ZERO;
            boolean ok = true;
            while (true) {
                Molit.Call call = molit.call(k.api(), k.code(), k.ym(), Molit.NUM_ROWS, pageNo, () -> {
                    try {
                        calls.attempt(k.api(), dir.resolve("calls.log"));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
                Molit.Result r = call.result();
                String st = r.status();
                switch (st) {
                    case "ok" -> stats.ok++;
                    case "zero" -> stats.zero++;
                    case "throttle" -> stats.throttle++;
                    case "error" -> stats.error++;
                    default -> { }
                }
                stats.wire += call.wire();
                if (st.equals("ok") || st.equals("zero")) {
                    writeGz(page(k, pageNo), call.body());
                } else if (call.body().length > 0) {
                    writeGz(dir.resolve("errors").resolve(k.api()).resolve(k.code())
                            .resolve(k.ym() + "_p" + pageNo + "_" + st + ".xml.gz"), call.body());
                }
                manifest(k, pageNo, call);
                switch (st) {
                    case "quota" -> {
                        return End.QUOTA;
                    }
                    case "auth" -> {
                        return End.AUTH;
                    }
                    case "throttle" -> {
                        return End.THROTTLE;
                    }
                    default -> { }
                }
                if (!st.equals("ok") && !st.equals("zero")) {
                    ok = false;
                    break;
                }
                BigInteger items = r.items().isEmpty() ? BigInteger.ZERO : new BigInteger(r.items());
                BigInteger total = r.total().isEmpty() ? BigInteger.ZERO : new BigInteger(r.total());
                got = got.add(items);
                if (st.equals("zero") || items.signum() == 0 || got.compareTo(total) >= 0) {
                    break;
                }
                pageNo++;
                sleeper.sleep(opt.sleepMillis());
            }
            if (ok) {
                writeAtomic(done(k), (got + "\n").getBytes(StandardCharsets.UTF_8));
                errorRun = 0;
            } else {
                stats.failed.add(k);
                errorRun++;
                if (errorRun >= opt.maxErrorRun()) {
                    return End.OUTAGE;
                }
            }
            if (n % 50 == 0 || n == keys.size()) {
                double min = (System.nanoTime() - started) / 6e10;
                log.printf("[%d/%d] %s %s | 받음 %d 0건 %d 오류 %d | %.1fMB | %.1f분%n", n, keys.size(), k.api(), k.ym(),
                        stats.ok, stats.zero, stats.error + stats.throttle, stats.wire / 1e6, min);
            }
            sleeper.sleep(opt.sleepMillis());
        }
        if (stats.capped > 0) {
            return End.CAP;
        }
        for (Key k : keys) {
            if (!Files.exists(done(k))) {
                return End.INCOMPLETE;
            }
        }
        return End.COMPLETE;
    }

    private void manifest(Key k, int pageNo, Molit.Call call) throws IOException {
        Path m = dir.resolve("manifest.csv");
        boolean fresh = !Files.exists(m) || Files.size(m) == 0;
        Molit.Result r = call.result();
        String time = LocalDateTime.now(clock.withZone(CallLog.KST)).format(STAMP);
        String row = PyCsv.line(List.of(time, k.api(), k.code(), k.ym(), String.valueOf(pageNo), r.status(),
                r.resultCode(), r.total(), r.items(), String.valueOf(call.wire()), String.valueOf(call.body().length),
                String.valueOf(call.seconds()), r.note()));
        Files.writeString(m, (fresh ? crlf(PyCsv.line(MANIFEST_FIELDS)) : "") + crlf(row), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
    }

    /** 수집기는 csv.DictWriter 기본(줄끝 \r\n)으로 썼다. PyCsv.line의 끝 \n만 바꾼다. */
    static String crlf(String line) {
        return line.substring(0, line.length() - 1) + "\r\n";
    }

    /** 임시 파일(.part)에 쓴 뒤 이름을 바꾼다. 죽어도 반쯤 쓴 .done이 남지 않는다(남은 .part는 cleanStray가 지운다). */
    static void writeAtomic(Path path, byte[] data) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".part");
        Files.write(tmp, data);
        FileOps.retry(() -> Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
    }

    /** gzip으로 쓴다(임시 파일에 쓴 뒤 이름을 바꾼다, 수집기 write_gz). */
    static void writeGz(Path path, byte[] data) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".part");
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(tmp))) {
            o.write(data);
        }
        FileOps.retry(() -> Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
    }
}
