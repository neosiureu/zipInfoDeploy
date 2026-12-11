package com.zipinfo.data.version;

import com.zipinfo.ai.data.Window;
import com.zipinfo.data.FileOps;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.CallLog;
import com.zipinfo.data.fetch.Molit;
import com.zipinfo.data.history.CodegoClient;
import com.zipinfo.data.history.CodegoPages;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 법정동 이력 확인(5단계 d판 4절). 얼린 이력 표를 만든 code.go.kr 쪽을 같은 조건으로 다시 받아, 같은 규칙(CodegoPages)으로
 * 표를 만들고 지금 쓰는 이력 표와 바이트로 댄다.
 * <ul>
 * <li>같으면 {@code <자료 뿌리>/history/checked.txt}에 확인한 날과 표 해시를 적는다. 창 끝날이 그날까지인 판은 다시 확인하지 않는다.</li>
 * <li>다르면 화면에는 갈래마다 코드 수만 낸다. 값은 {@code history/last/changes.tsv}에 쓴다. 새 이력은 사람이 보고 정한다
 *     (자동으로 새 표를 쓰지 않는다).</li>
 * <li>못 받으면(통신, 상태 코드, 글자 꼴, 쪽 꼴) 확인하지 못한 것이다. 받은 쪽은 {@code history/last/}에 남긴다.</li>
 * <li>언제: make가 새 판 ID의 창 끝날이 확인한 날보다 뒤일 때 받기 전에 한다. 확인한 날은 checked.txt의 표 해시가 지금 이력
 *     표와 같을 때 그 날이고, 아니면 얼린 날(2026-11-10)이다.</li>
 * <li>화면 글에는 쪽 이름·코드·이름을 넣지 않는다(쪽은 차례 번호로 적는다).</li>
 * </ul>
 */
public final class HistoryCheck {
    /** 얼린 이력 표를 code.go.kr 24쪽에서 뽑은 날. */
    public static final LocalDate FROZEN_DAY = LocalDate.of(2026, 11, 10);
    public static final String CHECKED = "checked.txt";
    public static final String LAST = "last";
    /** 다름이 나왔을 때 checked.txt를 옮겨 두는 폴더(#226, 7-0 설계 d판 6절). last/는 확인할 때마다 비우므로 쓰지 않는다. */
    public static final String MOVED = "moved";
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    /** 다를 때 세는 갈래(차례대로 먼저 맞는 하나로 센다). */
    static final List<String> KINDS = List.of("새 코드", "없어진 코드", "폐지로 바뀜", "현존으로 바뀜", "이름 바뀜", "그 밖 칸 바뀜");

    public enum Result { SAME, DIFFERENT, CANNOT }

    /** 쪽 하나를 받는다(실제는 CodegoClient::page, 시험은 가짜 서버). */
    public interface Source {
        String page(String sido, String sgg) throws IOException, InterruptedException;
    }

    /** 확인한 날과 그 날이 어디서 왔는지(화면 글). */
    public record Checked(LocalDate day, String what) {}

    private final Path dir;
    private final Path history;
    private final Path frozenPages;
    private final Clock clock;
    private final Molit.Sleeper sleeper;
    private final long sleepMillis;
    private final PrintStream out;

    public HistoryCheck(Path dir, Path history, Path frozenPages, Clock clock, Molit.Sleeper sleeper, long sleepMillis,
                        PrintStream out) {
        this.dir = dir;
        this.history = history;
        this.frozenPages = frozenPages;
        this.clock = clock;
        this.sleeper = sleeper;
        this.sleepMillis = sleepMillis;
        this.out = out;
    }

    static HistoryCheck of(VersionMaker.Settings s) {
        return new HistoryCheck(s.root.history(), s.history, s.codegoPages, s.clock, s.sleeper, s.codegoSleepMillis, s.out);
    }

    /** history-check 명령: 때와 상관없이 한 번 확인한다. 같으면 0, 다르면 1, 못 받으면 3. */
    public static int command(VersionMaker.Settings s) throws IOException, InterruptedException {
        try (RootLock lock = RootLock.take(s.root.dir)) {
            HistoryCheck hc = of(s);
            s.out.println("지금 확인한 날: " + hc.checked().what());
            return switch (hc.run(s.codego.get())) {
                case SAME -> 0;
                case DIFFERENT -> {
                    // 알림 줄은 사람 명령에서만 쓴다(make의 다름은 make_last.txt의 HISTORY로 알린다, 7-0 설계 d판 6절).
                    com.zipinfo.data.Alerts.append(s.root.dir, s.clock, "history-check", "HISTORY",
                            "법정동 이력이 얼린 표와 다르다. 확인 기록을 옮겼고 다음 make가 다시 확인한다");
                    yield 1;
                }
                case CANNOT -> 3;
            };
        }
    }

    /** 창의 끝날(마지막 달의 말일). */
    public static LocalDate endDay(Window w) {
        return YearMonth.parse(w.last(), YM).atEndOfMonth();
    }

    /** 이 창으로 받기 전에 확인해야 하는가: 창 끝날이 확인한 날보다 뒤면. */
    public static boolean due(Window w, LocalDate checked) {
        return endDay(w).isAfter(checked);
    }

    /** 확인한 날: checked.txt의 표 해시가 지금 이력 표와 같으면 그 날(얼린 날보다 앞이면 얼린 날), 아니면 얼린 날. */
    public Checked checked() throws IOException {
        Path f = dir.resolve(CHECKED);
        String frozen = "얼린 날 " + FROZEN_DAY;
        if (!Files.exists(f)) {
            return new Checked(FROZEN_DAY, frozen + ", 확인 기록 없음");
        }
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : Files.readString(f, StandardCharsets.UTF_8).split("\n")) {
            String[] kv = line.strip().split("\t");
            if (kv.length == 2) {
                m.put(kv[0], kv[1]);
            }
        }
        LocalDate day;
        try {
            day = LocalDate.parse(m.getOrDefault("확인한 날", ""));
        } catch (DateTimeParseException e) {
            return new Checked(FROZEN_DAY, frozen + ", 확인 기록을 읽지 못함");
        }
        if (!sha256(Files.readAllBytes(history)).equals(m.get("표 해시"))) {
            return new Checked(FROZEN_DAY, frozen + ", 확인 기록이 다른 이력 표의 것");
        }
        if (!day.isAfter(FROZEN_DAY)) {
            return new Checked(FROZEN_DAY, frozen);
        }
        return new Checked(day, day + ", history/" + CHECKED);
    }

    /** 한 번 확인한다. 얼린 쪽 폴더가 비었거나 쪽 이름 꼴이 다르면 멈춘다(설정 문제). */
    public Result run(Source src) throws IOException, InterruptedException {
        List<String> names = CodegoPages.pageNames(frozenPages);
        if (names.isEmpty()) {
            throw new Stop("얼린 code.go.kr 쪽이 없다(experiment/frozen/codego)");
        }
        for (int i = 0; i < names.size(); i++) {
            if (CodegoClient.target(names.get(i)) == null) {
                throw new Stop("얼린 code.go.kr 쪽 이름 꼴이 다르다(" + (i + 1) + "번째)");
            }
        }
        out.println("법정동 이력 확인: code.go.kr " + names.size() + "쪽을 얼린 쪽과 같은 조건으로 받는다");
        Path last = dir.resolve(LAST);
        try {
            FileOps.deleteTree(last);
            Files.createDirectories(last);
        } catch (IOException e) {
            return cannot("기록 폴더를 비우지 못했다(" + e.getClass().getSimpleName() + ")");
        }
        Map<String, String> pages = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                sleeper.sleep(sleepMillis);
            }
            String name = names.get(i);
            String[] t = CodegoClient.target(name);
            String label = (i + 1) + "번째 쪽";
            String text;
            try {
                text = src.page(t[0], t[1]);
            } catch (CodegoClient.Refused e) {
                return cannot(label + ": " + e.getMessage());
            } catch (IOException e) {
                return cannot(label + ": 통신 오류(" + e.getClass().getSimpleName() + ")");
            }
            try {
                Files.writeString(last.resolve(name + ".html"), text, StandardCharsets.UTF_8);
            } catch (IOException e) {
                return cannot("받은 쪽을 쓰지 못했다(" + e.getClass().getSimpleName() + ")");
            }
            try {
                CodegoPages.parse(label, text);
            } catch (CodegoPages.PageError e) {
                return cannot("쪽 꼴이 다르다: " + e.getMessage());
            }
            pages.put(name, text);
        }
        List<List<String>> rows;
        try {
            rows = CodegoPages.build(pages);
        } catch (CodegoPages.PageError e) {
            return cannot("표를 만들지 못했다: " + hide(e.getMessage(), names));
        }
        byte[] table = CodegoPages.csv(rows);
        String hash = sha256(table);
        Files.write(last.resolve("table.csv"), table);
        out.println("받은 쪽 " + names.size() + ", 표 줄 " + rows.size() + ", 표 해시 " + hash);
        if (Arrays.equals(table, Files.readAllBytes(history))) {
            LocalDate today = ZonedDateTime.now(clock.withZone(CallLog.KST)).toLocalDate();
            writeChecked(today, hash, names.size(), rows.size());
            out.println("얼린 이력 표와 같다. 확인한 날 " + today + "을 history/" + CHECKED + "에 적었다(창 끝날이 이날까지인 판은 다시 확인하지 않는다)");
            return Result.SAME;
        }
        List<List<String>> lines = new ArrayList<>();
        String counts;
        try {
            List<List<String>> old = PyCsv.readAll(history);
            if (old.isEmpty() || !old.get(0).equals(CodegoPages.HEADER)) {
                throw new Stop("머리줄");
            }
            Map<String, Integer> k = kinds(old.subList(1, old.size()), rows, lines);
            List<String> parts = new ArrayList<>();
            for (String kind : KINDS) {
                parts.add(kind + " " + k.getOrDefault(kind, 0));
            }
            counts = String.join(", ", parts);
            if (lines.isEmpty()) {
                counts += "(줄은 모두 같은데 바이트가 다르다)";
            }
        } catch (Stop | IOException e) {
            counts = "얼린 표를 줄로 읽지 못해 갈래는 세지 않았다";
        }
        writeChanges(last.resolve("changes.tsv"), lines);
        out.println("얼린 이력 표와 다르다: " + counts + ". 값은 history/" + LAST + "/changes.tsv에 있다(보내지 않는다)");
        moveChecked();
        return Result.DIFFERENT;
    }

    /**
     * #226(7-0 설계 d판 6절): 다름이 나오면 checked.txt를 moved/로 옮긴다. 그러면 확인한 날이 얼린 날로 돌아가 다음 make가 다시
     * 확인한다. make의 historyGate와 사람 명령이 같은 run()을 쓰므로 둘 다 옮긴다. 파일이 없으면 할 일이 없다.
     */
    private void moveChecked() throws IOException {
        Path f = dir.resolve(CHECKED);
        if (!Files.exists(f)) {
            return;
        }
        Path moved = dir.resolve(MOVED);
        Files.createDirectories(moved);
        String stamp = ZonedDateTime.now(clock.withZone(CallLog.KST)).format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"));
        Path dst = moved.resolve("checked_" + stamp + ".txt");
        for (int i = 2; Files.exists(dst); i++) {
            dst = moved.resolve("checked_" + stamp + "-" + i + ".txt");
        }
        Path d = dst;
        FileOps.retry(() -> Files.move(f, d, StandardCopyOption.ATOMIC_MOVE));
        out.println("확인 기록을 history/" + MOVED + "/" + d.getFileName() + "로 옮겼다. 다음 make가 다시 확인한다");
    }

    private Result cannot(String why) {
        out.println("법정동 이력을 확인하지 못했다: " + why);
        return Result.CANNOT;
    }

    /** 글 안의 쪽 이름을 차례 번호로 바꾼다(쪽 이름에 지역 코드가 든다). */
    static String hide(String message, List<String> names) {
        String m = message;
        for (int i = 0; i < names.size(); i++) {
            m = m.replace(names.get(i), (i + 1) + "번째 쪽");
        }
        return m;
    }

    /**
     * 옛 표와 새 표의 줄(머리 빼고, 칸은 HEADER 차례)을 코드로 맞춰 갈래마다 센다. lines에는 갈래, 코드, 옛 칸 여섯, 새 칸 여섯을 넣는다.
     * 한 코드는 KINDS 차례로 먼저 맞는 갈래 하나로만 센다.
     */
    static Map<String, Integer> kinds(List<List<String>> oldRows, List<List<String>> newRows, List<List<String>> lines) {
        Map<String, List<String>> a = byCode(oldRows);
        Map<String, List<String>> b = byCode(newRows);
        TreeSet<String> codes = new TreeSet<>(a.keySet());
        codes.addAll(b.keySet());
        Map<String, Integer> counts = new TreeMap<>();
        for (String code : codes) {
            List<String> o = a.get(code);
            List<String> n = b.get(code);
            String kind;
            if (o == null) {
                kind = "새 코드";
            } else if (n == null) {
                kind = "없어진 코드";
            } else if (o.equals(n)) {
                continue;
            } else if (o.get(4).equals("현존") && n.get(4).equals("폐지")) {
                kind = "폐지로 바뀜";
            } else if (o.get(4).equals("폐지") && n.get(4).equals("현존")) {
                kind = "현존으로 바뀜";
            } else if (!o.get(1).equals(n.get(1))) {
                kind = "이름 바뀜";
            } else {
                kind = "그 밖 칸 바뀜";
            }
            counts.merge(kind, 1, Integer::sum);
            List<String> line = new ArrayList<>(List.of(kind, code));
            line.addAll(o == null ? List.of("", "", "", "", "", "") : o.subList(1, 7));
            line.addAll(n == null ? List.of("", "", "", "", "", "") : n.subList(1, 7));
            lines.add(line);
        }
        return counts;
    }

    private static Map<String, List<String>> byCode(List<List<String>> rows) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (List<String> r : rows) {
            if (r.size() != CodegoPages.HEADER.size() || m.put(r.get(0), r) != null) {
                throw new Stop("표 꼴");
            }
        }
        return m;
    }

    private static void writeChanges(Path f, List<List<String>> lines) throws IOException {
        StringBuilder b = new StringBuilder("갈래\tcode");
        for (String side : List.of("옛 ", "새 ")) {
            for (String h : CodegoPages.HEADER.subList(1, 7)) {
                b.append('\t').append(side).append(h);
            }
        }
        b.append('\n');
        for (List<String> l : lines) {
            b.append(String.join("\t", l)).append('\n');
        }
        Files.writeString(f, b.toString(), StandardCharsets.UTF_8);
    }

    private void writeChecked(LocalDate day, String hash, int pageCount, int rowCount) throws IOException {
        String now = ZonedDateTime.now(clock.withZone(CallLog.KST)).format(STAMP);
        String text = "확인한 날\t" + day + "\n표 해시\t" + hash + "\n쪽\t" + pageCount + "\n줄\t" + rowCount + "\n시각\t" + now + "\n";
        Path tmp = dir.resolve(CHECKED + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Fsync.file(tmp);
        FileOps.retry(() -> Files.move(tmp, dir.resolve(CHECKED), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE));
        Fsync.dir(dir);
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
