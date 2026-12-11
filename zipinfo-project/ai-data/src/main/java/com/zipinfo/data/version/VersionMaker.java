package com.zipinfo.data.version;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Window;
import com.zipinfo.data.FileOps;
import com.zipinfo.data.Main;
import com.zipinfo.data.Stop;
import com.zipinfo.data.fetch.CallLog;
import com.zipinfo.data.fetch.Fetcher;
import com.zipinfo.data.fetch.Molit;
import com.zipinfo.data.fetch.RawCheck;
import com.zipinfo.data.fetch.RawPacker;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.juso.JusoException;
import com.zipinfo.data.juso.JusoPager;
import com.zipinfo.data.juso.LiveJibun;
import com.zipinfo.data.juso.TailRepair;
import com.zipinfo.data.replay.Build;
import com.zipinfo.data.replay.Inputs;
import com.zipinfo.data.replay.ReplayBuild;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 판 만들기(3단계 설계 b판 5절). make는 받기부터, import는 가진 원문 zip으로 만든다.
 * 창(5단계 d판 3절): make는 새 판 ID의 한국 날짜로 창을 정해 .part의 window.txt에 적고, 이어받기는 적힌 창을 쓴다.
 * 창이 적히지 않은 .part(4단계 코드가 남긴 것)는 잇지 않는다. import는 얼린 원문의 창(WINDOW_V1)이다.
 * 법정동 이력(5단계 d판 4절): 새 판의 창 끝날이 확인한 날보다 뒤면 .part를 만들기 전에 code.go.kr 쪽으로 확인한다.
 * <ol>
 * <li>OS 잠금, 디스크 지킴(3GB)</li>
 * <li>받기 → 확인(totalCount 문제 묶음은 두 번까지 다시 받기) → raw.zip</li>
 * <li>다듬기(2단계 build, 지번 검색은 부르기 구현) → 다섯 파일</li>
 * <li>파일 해시, version.txt → .part 이름 바꾸기</li>
 * <li>hold가 없으면: 해시를 다시 대고 내린 뒤 previous와 current를 바꾼다. hold가 있으면 바꾸지 않는다.</li>
 * <li>보관 정리</li>
 * </ol>
 * 끝 셋: 완료(0), 멈춤(1, failed/&lt;판 ID&gt;.txt, 이어 받지 않음), 이어받기(3, .part를 다음 make가 이어 받음).
 * 갈래(7-0 설계 d판 2·3절): 멈춤 기록에 갈래 줄을 더하고, make는 끝날 때마다 make_last.txt에 갈래를 적는다({@link #makeRecorded}).
 */
public final class VersionMaker {
    /** .part 안에 남기는 이어받기 까닭(이름·주소 없이). */
    public static final String STATE = "state.txt";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** 설정. 기본값은 설계 값이다. 시험은 짧게 바꾼다. */
    public static final class Settings {
        public Root root;
        public Path codes;
        public Path listings;
        public Path history;
        public Path jibunSeed;
        public Path roadSeed;
        public Clock clock = Clock.systemUTC();
        public Molit.Sleeper sleeper = Thread::sleep;
        public PrintStream out = System.out;
        public long minFreeBytes = 3L << 30;
        public Duration maxTime = Duration.ofHours(3);
        public int cap = 9_500;
        public int maxErrorRun = 3;
        public long sleepMillis = 300;
        public long jusoSleepMillis = 200;
        public int refetchRounds = 2;
        public int keepDays = 28;
        public int keepParts = 3;
        /** 국토부 부르기(키를 이때 읽는다. 없으면 멈춤). */
        public Supplier<Molit> molit;
        /** 도로명주소 부르기(시도 고리를 받아 만든다. 키가 없으면 JusoException). */
        public Function<Runnable, JusoClient> juso;
        /** code.go.kr 쪽 받기(5단계 d판 4절). make가 새 판의 창 끝날이 확인한 날보다 뒤면 받기 전에 부른다. */
        public Supplier<HistoryCheck.Source> codego;
        /** 얼린 code.go.kr 쪽 폴더: 다시 받을 쪽의 이름 목록이다. */
        public Path codegoPages;
        public long codegoSleepMillis = 1000;

        /** experiment 폴더의 얼린 입력: 매물, 이력, 지번·주소 검색의 처음 값. */
        public Settings experiment(Path e) {
            listings = e.resolve("frozen/example_listings_v1.csv");
            history = e.resolve("frozen/codego/codego_history_v1.csv");
            codegoPages = e.resolve("frozen/codego");
            jibunSeed = e.resolve("frozen/juso_jibun_v1.csv");
            roadSeed = e.resolve("frozen/juso_road_v1.csv");
            return this;
        }
    }

    private final Settings s;
    private final Root root;
    private final PrintStream out;
    /** 이번 make의 판 ID와 갈래(make_last.txt). 판 ID를 정하기 전이면 null이다. */
    private String lastId;
    private String lastKind;

    public VersionMaker(Settings s) {
        this.s = s;
        this.root = s.root;
        this.out = s.out;
    }

    // ------------------------------------------------------------------ make

    /**
     * make를 돌리고 끝을 make_last.txt에 적는다(7-0 설계 d판 3절). 화면과 끝 코드, 던지는 예외는 {@link #make}와 같다.
     * 예외의 갈래: 갈래를 실은 멈춤은 그 갈래(DISK·LOCK), 그 밖의 멈춤은 STOP, IOException과 UncheckedIOException(지번 덧붙이기)은
     * FILE, 끊김은 INTERRUPTED, 그 밖의 RuntimeException은 UNEXPECTED다. 이 줄을 쓰지 못해도 make의 끝은 바꾸지 않는다(화면에 한 줄 낸다).
     */
    public int makeRecorded() throws IOException, InterruptedException {
        Instant start = s.clock.instant();
        try {
            int code = make();
            record(start, code, lastKind == null ? (code == 0 ? "DONE" : code == 3 ? "RESUME" : "STOP") : lastKind);
            return code;
        } catch (Stop e) {
            record(start, 1, e.kind() == null ? "STOP" : e.kind());
            throw e;
        } catch (IOException e) {
            record(start, 1, "FILE");
            throw e;
        } catch (InterruptedException e) {
            record(start, 1, "INTERRUPTED");
            throw e;
        } catch (UncheckedIOException e) {
            record(start, 1, "FILE");
            throw e;
        } catch (RuntimeException e) {
            record(start, 1, "UNEXPECTED");
            throw e;
        }
    }

    private void record(Instant start, int code, String kind) {
        try {
            MakeLast.write(root, s.clock, start, lastId, code, kind);
        } catch (IOException | RuntimeException e) {
            out.println("make_last.txt를 쓰지 못했다(" + e.getClass().getSimpleName() + ")");
        }
    }

    public int make() throws IOException, InterruptedException {
        lastId = null;
        lastKind = null;
        try (RootLock lock = RootLock.take(root.dir)) {
            Molit molit = s.molit.get();
            List<String> codes = Inputs.codes(s.codes);
            guardDisk();
            seed();
            String id = resumable();
            boolean resumed = id != null;
            Window w;
            if (!resumed) {
                id = freshId();
                lastId = id;
                w = VersionWindow.forId(id);
                out.println("새 판 " + id + " (창 " + VersionWindow.text(w) + ")");
                // 차례(5단계 d판 3절): 판 ID → 창 → (필요하면) 이력 확인 → window.txt → fetch. resumable()은 fetch가 있는
                // .part만 집으니, fetch가 있는 .part에는 늘 온전한 창이 있고 이력 확인을 지났다.
                int stop = historyGate(id, w);
                if (stop >= 0) {
                    return stop;
                }
                Path part = root.part(id);
                Files.createDirectories(part);
                VersionWindow.write(part, w);
                Files.createDirectories(part.resolve("fetch"));
            } else {
                lastId = id;
                w = VersionWindow.read(root.part(id));
                Files.deleteIfExists(root.part(id).resolve(STATE));
                out.println("이어 받는 판 " + id + " (창 " + VersionWindow.text(w) + ")");
            }
            int code = fetchAndFinish(id, molit, codes, w);
            Versions.prune(root, s.clock, s.keepDays, s.keepParts, out);
            return code;
        }
    }

    /**
     * 법정동 이력 확인(5단계 d판 4절): 새 판의 창 끝날이 확인한 날보다 뒤면 받기 전에 확인한다. 계속하면 -1, 아니면 끝 코드.
     * 다르면 멈춤(1, failed), 확인하지 못하면 이어받기 멈춤(3, 다음 make가 다시 확인한다). 어느 쪽이든 .part를 만들기 전이라
     * 받은 원문은 없다.
     */
    private int historyGate(String id, Window w) throws IOException, InterruptedException {
        HistoryCheck hc = HistoryCheck.of(s);
        HistoryCheck.Checked c = hc.checked();
        if (!HistoryCheck.due(w, c.day())) {
            return -1;
        }
        out.println("창 끝날 " + HistoryCheck.endDay(w) + "이 확인한 날(" + c.what() + ")보다 뒤라 받기 전에 법정동 이력을 확인한다");
        return switch (hc.run(s.codego.get())) {
            case SAME -> -1;
            case DIFFERENT -> fail(id, "HISTORY", "법정동 이력이 얼린 표와 달라 받지 않았다(새 이력은 사람이 보고 정한다)");
            case CANNOT -> {
                out.println("멈춤(이어받기): 법정동 이력을 확인하지 못해 받지 않았다. 지금 판은 그대로다. 다음 make가 다시 확인한다");
                lastKind = "RESUME";
                yield 3;
            }
        };
    }

    private int fetchAndFinish(String id, Molit molit, List<String> codes, Window w)
            throws IOException, InterruptedException {
        Path part = root.part(id);
        Path fetchDir = part.resolve("fetch");
        List<String> apis = List.copyOf(Molit.PATHS.keySet());
        List<String> months = Inputs.months(w);
        CallLog calls = new CallLog(root.calls(), s.clock, "make");
        Instant deadline = s.clock.instant().plus(s.maxTime);
        Fetcher f = new Fetcher(molit, calls, fetchDir,
                new Fetcher.Options(s.sleepMillis, s.cap, s.maxErrorRun, deadline), s.sleeper, s.clock, out);
        List<Fetcher.Key> keys = Fetcher.keys(apis, codes, months);
        Fetcher.End end = fetchAll(f, keys);
        if (end != Fetcher.End.COMPLETE) {
            return stopped(id, end);
        }
        Path raw = part.resolve("raw.zip");
        RawCheck.Result chk;
        for (int round = 0; ; round++) {
            RawPacker.pack(fetchDir, id, Root.idTime(id), raw);
            try {
                chk = RawCheck.check(raw, apis, codes, months);
            } catch (Stop e) {
                return fail(id, "CHECK", "확인 멈춤: " + e.getMessage());
            }
            out.println("확인: " + chk.summaryLine());
            if (chk.problems().isEmpty()) {
                break;
            }
            List<Fetcher.Key> again = refetchable(chk);
            if (again == null) {
                return fail(id, "CHECK", "확인 문제: " + kinds(chk));
            }
            if (round >= s.refetchRounds) {
                return fail(id, "CHECK", "다시 받기 " + s.refetchRounds + "번 뒤에도 확인 문제: " + kinds(chk));
            }
            for (Fetcher.Key k : again) {
                f.forget(k);
            }
            out.println("받는 도중 totalCount가 바뀐 묶음 " + again.size() + "개를 지우고 다시 받는다(" + (round + 1) + "번째)");
            end = fetchAll(f, again);
            if (end != Fetcher.End.COMPLETE) {
                return stopped(id, end);
            }
        }
        return finish(id, "make", raw, chk, w);
    }

    /** 한 번 돌고, 오류로 끝난 묶음만 한 번 더 돈다. */
    private Fetcher.End fetchAll(Fetcher f, List<Fetcher.Key> keys) throws IOException, InterruptedException {
        Fetcher.End end = f.fetch(keys);
        if (end == Fetcher.End.INCOMPLETE) {
            List<Fetcher.Key> rest = f.missing(keys);
            out.println("오류로 끝난 묶음 " + rest.size() + "개를 한 번 더 받는다");
            end = f.fetch(rest);
        }
        return end;
    }

    /** 다시 받으면 풀릴 문제(totalCount)만 있으면 그 묶음들, 아니면 null. */
    public static List<Fetcher.Key> refetchable(RawCheck.Result chk) {
        Set<Fetcher.Key> keys = new LinkedHashSet<>();
        for (RawCheck.Problem p : chk.problems()) {
            if (p.key() == null || !RawCheck.REFETCH.contains(p.kind())) {
                return null;
            }
            keys.add(p.key());
        }
        return new ArrayList<>(keys);
    }

    /** 문제 갈래마다 수(묶음 이름은 내지 않는다). */
    static String kinds(RawCheck.Result chk) {
        Map<String, Integer> m = new java.util.TreeMap<>();
        for (RawCheck.Problem p : chk.problems()) {
            m.merge(p.kind(), 1, Integer::sum);
        }
        List<String> parts = new ArrayList<>();
        m.forEach((k, v) -> parts.add(k + " " + v));
        return String.join(", ", parts);
    }

    private int stopped(String id, Fetcher.End end) throws IOException {
        String why = switch (end) {
            case QUOTA -> "일일 한도";
            case THROTTLE -> "다시 불러도 계속되는 초당 한도";
            case CAP -> "하루 상한(API마다 " + s.cap + "번)";
            case TIME -> "make 시간 상한(" + s.maxTime.toMinutes() + "분)";
            case OUTAGE -> "다시 부르기를 다 하고도 오류로 끝난 묶음이 잇달아 " + s.maxErrorRun + "개(긴 장애)";
            case INCOMPLETE -> "오류로 끝난 묶음이 남음";
            case AUTH -> null;
            case COMPLETE -> throw new IllegalStateException();
        };
        if (why == null) {
            return fail(id, "KEY", "키 문제(서비스키 등록이나 활용신청을 probe로 본다)");
        }
        Files.writeString(root.part(id).resolve(STATE), why + " (" + now() + ")\n", StandardCharsets.UTF_8);
        out.println("멈춤(이어받기): " + why + ". 지금 판은 그대로다. 다음 make가 " + id + "를 이어 받는다");
        lastKind = "RESUME";
        return 3;
    }

    /**
     * 멈춤 기록(7-0 설계 d판 2절): 판·시각·까닭 세 줄은 그대로 두고 갈래 줄을 더한다.
     * MULTI_SOURCE는 칸 수 줄을 더하고, 칸 목록을 failed/&lt;판 ID&gt;_cells.tsv에 쓴다(지역 코드가 든다: 화면에 내지 않는다).
     */
    private int fail(String id, String kind, String reason) throws IOException {
        return fail(id, kind, reason, null);
    }

    private int fail(String id, String kind, String reason, Stop multi) throws IOException {
        Path f = root.failed(id);
        Files.createDirectories(f.getParent());
        String extra = "";
        String shown = reason;
        if (multi != null) {
            int n = multi.cellCount();
            extra = "칸\t" + n + "\n";
            shown = reason + "(" + Stop.MULTI_SOURCE + ", 칸 " + n + "개)";
            StringBuilder b = new StringBuilder("영역\tAPI\t달\t후보\t건수\n");
            for (List<String> r : multi.cells()) {
                b.append(String.join("\t", r)).append('\n');
            }
            Files.writeString(f.resolveSibling(id + "_cells.tsv"), b.toString(), StandardCharsets.UTF_8);
        }
        Files.writeString(f, "판\t" + id + "\n시각\t" + now() + "\n까닭\t" + reason + "\n갈래\t" + kind + "\n" + extra,
                StandardCharsets.UTF_8);
        out.println("멈춤: " + shown + ". 지금 판은 그대로다(failed/" + id + ".txt)");
        lastKind = kind;
        return 1;
    }

    private String now() {
        return ZonedDateTime.now(s.clock.withZone(CallLog.KST)).format(STAMP);
    }

    // ------------------------------------------------------------------ import

    /** 가진 원문 zip으로 판을 만든다(받기만 건너뛴다). 얼린 원문을 첫 판으로 넣을 때와 시험에 쓴다. */
    public int importZip(Path snap) throws IOException {
        try (RootLock lock = RootLock.take(root.dir)) {
            if (!Files.isRegularFile(snap)) {
                throw new Stop("원문 zip이 없다: " + snap.getFileName());
            }
            Inputs.codes(s.codes);
            guardDisk();
            seed();
            String id = freshId();
            Path part = root.part(id);
            Files.createDirectories(part);
            out.println("새 판 " + id + "(가진 원문 zip을 들인다)");
            Path raw = part.resolve("raw.zip");
            Files.copy(snap, raw);
            int code = checkAndFinish(id, raw);
            Versions.prune(root, s.clock, s.keepDays, s.keepParts, out);
            return code;
        }
    }

    private int checkAndFinish(String id, Path raw) throws IOException {
        RawCheck.Result chk;
        try {
            chk = RawCheck.check(raw, List.copyOf(Molit.PATHS.keySet()), Inputs.codes(s.codes),
                    Inputs.months(DataFiles.WINDOW_V1));
        } catch (Stop e) {
            return fail(id, "CHECK", "확인 멈춤: " + e.getMessage());
        }
        out.println("확인: " + chk.summaryLine());
        if (!chk.problems().isEmpty()) {
            return fail(id, "CHECK", "확인 문제: " + kinds(chk));
        }
        return finish(id, "import", raw, chk, DataFiles.WINDOW_V1);
    }

    // ------------------------------------------------------------------ 다듬기와 판

    private int finish(String id, String command, Path raw, RawCheck.Result chk, Window w) throws IOException {
        Path part = root.part(id);
        Path outDir = part.resolve("out");
        FileOps.deleteTree(outDir);
        for (String n : names()) {
            if (!n.equals("raw.zip")) {
                Files.deleteIfExists(part.resolve(n));
            }
        }
        CallLog jusoCalls = new CallLog(root.calls(), s.clock, command);
        JusoPager pager = new JusoPager(s.clock, s.sleeper, s.jusoSleepMillis);
        Supplier<JusoClient> client = () -> s.juso.apply(() -> {
            try {
                jusoCalls.attempt("juso", null);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        LiveJibun[] jibun = new LiveJibun[1];
        ReplayBuild.Counts c;
        try {
            TailRepair repair = new TailRepair(root.dir.resolve("failed").resolve("juso"), root.dir, s.clock, command, out);
            c = Build.run(raw, w, s.codes, s.listings, s.history,
                    () -> jibun[0] = LiveJibun.open(root.jibun(), client, pager, repair), root.jibun(), outDir);
        } catch (Stop e) {
            boolean multi = Stop.MULTI_SOURCE.equals(e.kind());
            return fail(id, multi ? Stop.MULTI_SOURCE : "CLEAN", "다듬기 멈춤: " + e.getMessage(), multi ? e : null);
        } catch (JusoException e) {
            return fail(id, e.key() ? "KEY" : "CLEAN", "다듬기 멈춤: " + e.getMessage());
        }
        if (jibun[0] != null && jibun[0].added() > 0) {
            out.println("지번 검색: 새로 부른 검색어 " + jibun[0].added() + "개, 시도 " + jibun[0].calls() + "번");
        }
        List<String> files = new ArrayList<>(List.of("raw.zip"));
        files.addAll(ReplayBuild.OUT_FILES);
        for (String n : ReplayBuild.OUT_FILES) {
            FileOps.retry(() -> Files.move(outDir.resolve(n), part.resolve(n)));
        }
        FileOps.deleteTree(outDir);
        if (Files.exists(root.jibun())) {
            Files.copy(root.jibun(), part.resolve("juso_jibun.csv"));
            files.add("juso_jibun.csv");
        }
        FileOps.deleteTree(part.resolve("fetch"));
        Files.deleteIfExists(part.resolve(STATE));
        Files.deleteIfExists(part.resolve(VersionWindow.FILE));
        writeInfo(id, command, raw, chk, c, files, w);
        Fsync.tree(part);
        Fsync.dir(root.versions());
        Path v = root.version(id);
        FileOps.retry(() -> Files.move(part, v, StandardCopyOption.ATOMIC_MOVE));
        Fsync.dir(root.versions());
        out.println("판 " + id + "을 만들었다: " + Build.countLine(c));
        for (String line : ReplayBuild.hashLines(v)) {
            out.println(line);
        }
        String hold = root.read(root.hold());
        if (hold != null) {
            out.println("hold(" + hold + ")가 있어 지금 판을 바꾸지 않았다. release 뒤 다음 make부터 바꾼다");
            lastKind = "HELD";
            return 0;
        }
        try {
            Versions.switchTo(root, id);
        } catch (IOException e) {
            return fail(id, "SWITCH", "새 판을 다시 대 보니 다르다(" + e.getMessage() + "). 지금 판을 바꾸지 않았다");
        }
        String prev = root.read(root.previous());
        out.println("지금 판: " + id + (prev == null ? "" : " (바로 앞 판 " + prev + ")"));
        lastKind = "DONE";
        return 0;
    }

    private static List<String> names() {
        List<String> n = new ArrayList<>(List.of("raw.zip", "juso_jibun.csv", VersionInfo.NAME));
        n.addAll(ReplayBuild.OUT_FILES);
        return n;
    }

    private void writeInfo(String id, String command, Path raw, RawCheck.Result chk, ReplayBuild.Counts c,
                           List<String> files, Window w) throws IOException {
        Path part = root.part(id);
        List<String[]> lines = new ArrayList<>();
        lines.add(new String[] {"판", id});
        lines.add(new String[] {"상태", "완료"});
        lines.add(new String[] {"명령", command});
        lines.add(new String[] {"창", VersionWindow.text(w)});
        String[] range = VersionInfo.receivedRange(raw);
        lines.add(new String[] {"받은 시각", range[0], range[1]});
        for (Map.Entry<String, Integer> e : VersionInfo.attempts(raw).entrySet()) {
            lines.add(new String[] {"시도", e.getKey(), String.valueOf(e.getValue())});
        }
        lines.add(new String[] {"입력", "codes", ReplayBuild.sha256(s.codes)});
        lines.add(new String[] {"입력", "listings", ReplayBuild.sha256(s.listings)});
        lines.add(new String[] {"입력", "history", ReplayBuild.sha256(s.history)});
        lines.add(new String[] {"입력", "juso", Files.exists(root.jibun()) ? ReplayBuild.sha256(root.jibun()) : "없음"});
        lines.add(new String[] {"코드", "ai-data", VersionInfo.codeHash(Main.class)});
        lines.add(new String[] {"코드", "ai-core", VersionInfo.codeHash(DataFiles.class)});
        lines.add(new String[] {"자바", Runtime.version().toString()});
        lines.add(new String[] {"확인", chk.summaryLine()});
        lines.add(new String[] {"셈", Build.countLine(c)});
        String text = VersionInfo.text(lines, part, files);
        Path tmp = part.resolve(VersionInfo.NAME + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Fsync.file(tmp);
        FileOps.retry(() -> Files.move(tmp, part.resolve(VersionInfo.NAME), StandardCopyOption.ATOMIC_MOVE));
    }

    // ------------------------------------------------------------------작은 것들

    /**
     * 이어 받을 .part: 가장 늦은 .part가 make의 것(fetch 폴더가 있음)이고 멈춤 표시가 없고 창이 적혀 있을 때만.
     * 창이 적히지 않은 .part는 4단계 코드가 남긴 것이다(창 WINDOW_V1). 판 ID 날짜로 이으면 창이 달라져 확인에서 멈추므로
     * 잇지 않고 새로 받는다. 그 .part는 보관 정리(최근 셋)에 맡긴다.
     */
    String resumable() throws IOException {
        List<String> parts = root.parts();
        if (parts.isEmpty()) {
            return null;
        }
        String last = parts.get(parts.size() - 1);
        if (Files.exists(root.failed(last)) || !Files.isDirectory(root.part(last).resolve("fetch"))) {
            return null;
        }
        if (!Files.exists(root.part(last).resolve(VersionWindow.FILE))) {
            out.println("창 기록이 없는 .part " + last + "는 잇지 않는다(새로 받는다)");
            return null;
        }
        return last;
    }

    private String freshId() {
        String id = Root.newId(s.clock);
        if (Files.exists(root.version(id)) || Files.exists(root.part(id))) {
            throw new Stop("같은 판 ID(같은 초)가 이미 있다. 1초 뒤 다시 친다");
        }
        return id;
    }

    private void guardDisk() throws IOException {
        long free = Files.getFileStore(root.dir).getUsableSpace();
        if (free < s.minFreeBytes) {
            throw Stop.of("DISK", String.format("디스크 남은 공간이 %.1fGB로 %.1fGB보다 적다. 받지 않고 멈춘다",
                    free / 1073741824.0, s.minFreeBytes / 1073741824.0));
        }
    }

    /** 쌓는 도로명주소 파일이 없으면 얼린 파일을 베껴 처음 값으로 둔다. */
    private void seed() throws IOException {
        seedOne(s.jibunSeed, root.jibun());
        seedOne(s.roadSeed, root.road());
    }

    private static void seedOne(Path src, Path dst) throws IOException {
        if (Files.exists(dst) || src == null || !Files.exists(src)) {
            return;
        }
        Files.createDirectories(dst.getParent());
        Path tmp = dst.resolveSibling(dst.getFileName() + ".tmp");
        Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING);
        Fsync.file(tmp);
        FileOps.retry(() -> Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE));
        Fsync.dir(dst.getParent());
    }
}
