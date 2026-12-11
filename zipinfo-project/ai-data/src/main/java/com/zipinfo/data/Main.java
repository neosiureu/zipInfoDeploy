package com.zipinfo.data;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.data.clean.FrozenJibun;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.diff.VersionDiff;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.Molit;
import com.zipinfo.data.history.CodegoClient;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.replay.Build;
import com.zipinfo.data.replay.ReplayBuild;
import com.zipinfo.data.version.Freeze;
import com.zipinfo.data.version.HistoryCheck;
import com.zipinfo.data.version.Probe;
import com.zipinfo.data.version.Root;
import com.zipinfo.data.version.RootLock;
import com.zipinfo.data.version.StoreCheck;
import com.zipinfo.data.version.VersionMaker;
import com.zipinfo.data.version.Versions;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 실제 자료 층 명령. 화면에는 수, 해시, 줄 번호, 칸 이름, 상태만 낸다. 거래 줄·이름·주소·지역 코드·키는 내지 않는다.
 * <p>2단계(설계 b판 2.6)</p>
 * <ul>
 * <li>{@code build --snap <zip> --codes <txt> --listings <csv> --history <csv> --juso <csv> --out <폴더>}:
 *     새 폴더에 다섯 파일(재생 파일 셋, cancels_v1.csv, summary_v1.txt)을 쓴다. 폴더가 이미 있으면 멈춘다.
 *     쓰는 동안은 {@code <폴더>.part}에 쓰고 다 쓴 뒤 이름을 바꾼다. 멈추면 결과 폴더는 생기지 않는다(.part도 지운다).
 *     위 폴더가 없으면 만든다.</li>
 * <li>{@code compare <기준 폴더> <새 폴더>}: 다섯 이름의 파일을 바이트로 댄다. 기준에 없는 파일은 건너뛴다.
 *     다르면 다른 줄 수와 처음 스무 줄의 줄 번호·칸 이름을 화면에 낸다. 값까지 든 목록은 새 폴더의 diff_*.tsv에 쓴다(보내지 않는다).</li>
 * </ul>
 * <p>3단계(설계 b판 6절). 자료 뿌리를 바꾸는 명령은 모두 OS 잠금(make.lock) 안에서 돈다. 키는 환경 변수에서만 읽는다.</p>
 * <ul>
 * <li>{@code make --root <자료 뿌리> --codes <txt> --experiment <폴더>}: 판 하나를 만든다(받기부터). 키 MOLIT_SERVICE_KEY,
 *     지번 검색을 부를 일이 생기면 JUSO_KEY.</li>
 * <li>{@code import --root <자료 뿌리> --codes <txt> --experiment <폴더> --snap <zip>}: 가진 원문 zip으로 판을 만든다.</li>
 * <li>{@code probe --root <자료 뿌리> --codes <txt> --experiment <폴더>}: API마다 한 번, 도로명주소 한 번 불러 본다.</li>
 * <li>{@code list --root <자료 뿌리>}, {@code use --root <자료 뿌리> --id <판 ID>}, {@code release --root <자료 뿌리>},
 *     {@code prune --root <자료 뿌리>}</li>
 * <li>{@code store --root <자료 뿌리> --experiment <폴더>}: 지금 판을 엔진처럼 열어 본다(읽기만). 순서 2 결과가 있으면 DataFiles.load와 댄다.</li>
 * </ul>
 * <p>4단계(설계 a판 3절)</p>
 * <ul>
 * <li>{@code diff --root <자료 뿌리> --old <판 ID> --new <판 ID>}: 두 판의 원문과 다섯 파일을 댄다(판 폴더는 읽기만).
 *     화면에는 수만, 값까지 든 것은 {@code <자료 뿌리>/diffs/}에 쓴다. 멈춘 make의 .part는 원문만 댄다.</li>
 * </ul>
 * <p>5단계(설계 d판 4절)</p>
 * <ul>
 * <li>{@code history-check --root <자료 뿌리> --experiment <폴더>}: 법정동 이력을 한 번 확인한다(code.go.kr 쪽을 얼린 쪽과 같은
 *     조건으로 받아 얼린 이력 표와 바이트로 댄다). 같으면 0, 다르면 1, 못 받으면 3. make도 새 판의 창 끝날이 확인한 날보다
 *     뒤면 받기 전에 같은 확인을 한다.</li>
 * <li>{@code freeze --root <자료 뿌리> --experiment <폴더> --data v2 [--id <판 ID>]}(5-3 설계 c판 5절): 판 하나(주지 않으면 지금 판)를
 *     prep/out/v2/에 바이트 그대로 얼리고 창 파일(창과 잠정 길이)과 해시 목록 prep/expected_v2.txt를 쓴다. 이미 있으면 멈춘다.</li>
 * </ul>
 * 시험만 쓰는 인자: {@code --molit-base <주소>}, {@code --juso-url <주소>}, {@code --codego-base <주소>}(가짜 서버).
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        System.exit(run(args, out));
    }

    public static int run(String[] args, PrintStream out) {
        return run(args, out, System.getenv());
    }

    /** env: 키를 읽는 환경 변수(시험은 따로 넘긴다). */
    public static int run(String[] args, PrintStream out, Map<String, String> env) {
        try {
            String cmd = args.length >= 1 ? args[0] : "";
            String[] rest = args.length >= 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0];
            switch (cmd) {
                case "build":
                    return build(options(rest, "snap", "codes", "listings", "history", "juso", "out"), out);
                case "compare":
                    if (args.length == 3) {
                        return compare(Path.of(args[1]), Path.of(args[2]), out);
                    }
                    break;
                case "make":
                    // make만 끝을 make_last.txt에 적는다(7-0 설계 d판 3절). 화면과 끝 코드는 같다.
                    return maker(options(rest, "root", "codes", "experiment"), out, env).makeRecorded();
                case "import": {
                    Map<String, String> o = options(rest, "root", "codes", "experiment", "snap");
                    return maker(o, out, env).importZip(Path.of(o.get("snap")));
                }
                case "probe": {
                    Map<String, String> o = options(rest, "root", "codes", "experiment");
                    VersionMaker.Settings st = settings(o, out, env);
                    return Probe.run(st.root, st.codes, st.roadSeed, st.clock, st.molit, st.juso, out);
                }
                case "history-check":
                    return HistoryCheck.command(settings(options(rest, "root", "experiment"), out, env));
                case "freeze": {
                    Map<String, String> o = options(rest, List.of("id"), "root", "experiment", "data");
                    return Freeze.run(new Root(Path.of(o.get("root"))), Path.of(o.get("experiment")), o.get("data"), o.get("id"), out);
                }
                case "list":
                    return Versions.list(new Root(Path.of(options(rest, "root").get("root"))), out);
                case "diff": {
                    Map<String, String> o = options(rest, "root", "old", "new");
                    return VersionDiff.run(new Root(Path.of(o.get("root"))), o.get("old"), o.get("new"), out);
                }
                case "store": {
                    Map<String, String> o = options(rest, "root", "experiment");
                    return StoreCheck.run(new Root(Path.of(o.get("root"))), Path.of(o.get("experiment")), out);
                }
                case "use": {
                    Map<String, String> o = options(rest, "root", "id");
                    Root root = new Root(Path.of(o.get("root")));
                    try (RootLock l = RootLock.take(root.dir)) {
                        return Versions.use(root, o.get("id"), out);
                    }
                }
                case "release": {
                    Root root = new Root(Path.of(options(rest, "root").get("root")));
                    try (RootLock l = RootLock.take(root.dir)) {
                        return Versions.release(root, out);
                    }
                }
                case "prune": {
                    Root root = new Root(Path.of(options(rest, "root").get("root")));
                    VersionMaker.Settings st = new VersionMaker.Settings();
                    try (RootLock l = RootLock.take(root.dir)) {
                        Versions.prune(root, st.clock, st.keepDays, st.keepParts, out);
                        return 0;
                    }
                }
                default:
                    break;
            }
            out.println("쓰는 법: build --snap <zip> --codes <txt> --listings <csv> --history <csv> --juso <csv> --out <폴더>"
                    + " | compare <기준 폴더> <새 폴더>"
                    + " | make|probe --root <자료 뿌리> --codes <txt> --experiment <폴더>"
                    + " | import --root <자료 뿌리> --codes <txt> --experiment <폴더> --snap <zip>"
                    + " | list|release|prune --root <자료 뿌리> | use --root <자료 뿌리> --id <판 ID>"
                    + " | store --root <자료 뿌리> --experiment <폴더>"
                    + " | diff --root <자료 뿌리> --old <판 ID> --new <판 ID>"
                    + " | history-check --root <자료 뿌리> --experiment <폴더>"
                    + " | freeze --root <자료 뿌리> --experiment <폴더> --data v2 [--id <판 ID>]");
            return 2;
        } catch (Stop e) {
            out.println("멈춤: " + scrub(e.getMessage(), env));
            return 1;
        } catch (IOException e) {
            out.println("멈춤(파일): " + e.getClass().getSimpleName() + ": " + scrub(e.getMessage(), env));
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("멈춤: 끊겼다");
            return 1;
        } catch (RuntimeException e) {
            // 마지막 그물(상대 a판 묶음 검토): 잡지 못한 예외를 JVM이 스택 추적째 찍지 않게 한다. 글은 키를 가린 뒤에만 낸다.
            out.println("멈춤(뜻밖의 오류): " + e.getClass().getSimpleName() + ": " + scrub(e.getMessage(), env));
            return 1;
        }
    }

    /**
     * 화면에 내는 오류 글에서 키를 가린다: 주소 인자(serviceKey·confmKey=…)를 가리고, 환경 변수의 키 글자 그대로와
     * 인코딩한 것도 가린다(네 글자보다 짧은 값은 키가 아니라고 보고 건드리지 않는다).
     */
    public static String scrub(String text, Map<String, String> env) {
        String t = Http.mask(text);
        for (String name : List.of(Molit.KEY_ENV, JusoClient.KEY_ENV)) {
            String v = env.get(name);
            if (v == null) {
                continue;
            }
            for (String s : List.of(v, v.strip(), URLEncoder.encode(v.strip(), StandardCharsets.UTF_8))) {
                if (s.length() >= 4) {
                    t = t.replace(s, "***");
                }
            }
        }
        return t;
    }

    static VersionMaker.Settings settings(Map<String, String> o, PrintStream out, Map<String, String> env) {
        VersionMaker.Settings s = new VersionMaker.Settings().experiment(Path.of(o.get("experiment")));
        s.root = new Root(Path.of(o.get("root")));
        s.codes = o.containsKey("codes") ? Path.of(o.get("codes")) : null;
        s.out = out;
        s.clock = Clock.systemUTC();
        String molitBase = o.getOrDefault("molit-base", Molit.DEFAULT_BASE);
        String jusoUrl = o.getOrDefault("juso-url", JusoClient.DEFAULT_URL);
        Molit.Sleeper sleeper = s.sleeper;
        s.molit = () -> new Molit(new Http(Duration.ofSeconds(10), Duration.ofSeconds(60)), molitBase,
                env.get(Molit.KEY_ENV), Molit.RETRY_WAITS, sleeper);
        s.juso = hook -> new JusoClient(new Http(Duration.ofSeconds(10), Duration.ofSeconds(30)), jusoUrl,
                env.get(JusoClient.KEY_ENV), List.of(2, 5), sleeper, hook);
        String codegoBase = o.getOrDefault("codego-base", CodegoClient.DEFAULT_BASE);
        s.codego = () -> new CodegoClient(new Http(Duration.ofSeconds(10), Duration.ofSeconds(60)), codegoBase,
                CodegoClient.RETRY_WAITS, sleeper)::page;
        return s;
    }

    static VersionMaker maker(Map<String, String> o, PrintStream out, Map<String, String> env) {
        return new VersionMaker(settings(o, out, env));
    }

    private static final List<String> OPTIONAL = List.of("molit-base", "juso-url", "codego-base");

    private static Map<String, String> options(String[] a, String... need) {
        return options(a, List.of(), need);
    }

    /** optional: 이 명령에서만 받는 칸(없어도 된다). */
    private static Map<String, String> options(String[] a, List<String> optional, String... need) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < a.length; i += 2) {
            if (!a[i].startsWith("--")) {
                throw new Stop("모르는 인자: " + a[i]);
            }
            m.put(a[i].substring(2), a[i + 1]);
        }
        if (a.length % 2 != 0) {
            throw new Stop("인자 수가 맞지 않는다");
        }
        for (String k : need) {
            if (!m.containsKey(k)) {
                throw new Stop("--" + k + "이 없다");
            }
        }
        for (String k : m.keySet()) {
            if (!List.of(need).contains(k) && !OPTIONAL.contains(k) && !optional.contains(k)) {
                throw new Stop("모르는 인자: --" + k);
            }
        }
        return m;
    }

    static int build(Map<String, String> o, PrintStream out) throws IOException {
        Path dir = Path.of(o.get("out")).toAbsolutePath().normalize();
        Path part = dir.resolveSibling(dir.getFileName() + ".part");
        if (Files.exists(dir)) {
            throw new Stop("결과 폴더가 이미 있다(덮어쓰지 않는다): " + dir.getFileName());
        }
        if (Files.exists(part)) {
            throw new Stop("앞서 멈춘 build의 " + part.getFileName() + " 폴더가 남아 있다(지운 뒤 다시 친다)");
        }
        Path jusoFile = Path.of(o.get("juso"));
        ReplayBuild.Counts c = Build.run(Path.of(o.get("snap")), DataFiles.WINDOW_V1, Path.of(o.get("codes")),
                Path.of(o.get("listings")), Path.of(o.get("history")), () -> FrozenJibun.load(jusoFile), jusoFile, part);
        try {
            retry(() -> Files.move(part, dir, StandardCopyOption.ATOMIC_MOVE));
        } catch (IOException | RuntimeException e) {
            FileOps.cleanupAfter(part, e);
            throw e;
        }
        out.println(Build.countLine(c));
        for (String line : ReplayBuild.hashLines(dir)) {
            out.println(line);
        }
        return 0;
    }

    /** 2단계 시험이 부르던 자리(FileOps로 옮겼다). */
    static void retry(FileOps.FileStep step) throws IOException {
        FileOps.retry(step);
    }

    static int compare(Path base, Path fresh, PrintStream out) throws IOException {
        int diff = 0;
        int seen = 0;
        for (String n : ReplayBuild.OUT_FILES) {
            Path a = base.resolve(n);
            Path b = fresh.resolve(n);
            if (!Files.exists(a)) {
                out.println("건너뜀 " + n + ": 기준에 없다");
                continue;
            }
            seen++;
            if (!Files.exists(b)) {
                out.println("다름 " + n + ": 새 폴더에 없다");
                diff++;
                continue;
            }
            if (Arrays.equals(Files.readAllBytes(a), Files.readAllBytes(b))) {
                out.println("같음 " + n + " " + ReplayBuild.sha256(b));
                continue;
            }
            diff++;
            report(n, a, b, fresh, out);
        }
        out.println("대기: " + (diff == 0 && seen > 0 ? "모두 같음(" + seen + "개)" : "다름 " + diff + "개(댄 파일 " + seen + "개)"));
        return diff == 0 && seen > 0 ? 0 : 1;
    }

    /** 다른 파일의 줄 단위 차이. 화면에는 줄 번호와 칸 이름만, 파일에는 값까지. */
    private static void report(String n, Path a, Path b, Path fresh, PrintStream out) throws IOException {
        List<String> la = lines(a);
        List<String> lb = lines(b);
        boolean csv = n.endsWith(".csv");
        List<String> header = csv && !la.isEmpty() ? PyCsv.parse(la.get(0) + "\n").get(0) : List.of();
        StringBuilder file = new StringBuilder("줄\t칸\t기준\t새것\n");
        List<String> shown = new ArrayList<>();
        int count = 0;
        int max = Math.max(la.size(), lb.size());
        for (int i = 0; i < max; i++) {
            String x = i < la.size() ? la.get(i) : null;
            String y = i < lb.size() ? lb.get(i) : null;
            if (x != null && x.equals(y)) {
                continue;
            }
            count++;
            List<String> cols = new ArrayList<>();
            if (csv && x != null && y != null) {
                List<String> fx = PyCsv.parse(x + "\n").isEmpty() ? List.of() : PyCsv.parse(x + "\n").get(0);
                List<String> fy = PyCsv.parse(y + "\n").isEmpty() ? List.of() : PyCsv.parse(y + "\n").get(0);
                for (int k = 0; k < Math.max(fx.size(), fy.size()); k++) {
                    String vx = k < fx.size() ? fx.get(k) : "";
                    String vy = k < fy.size() ? fy.get(k) : "";
                    if (!vx.equals(vy)) {
                        String col = k < header.size() ? header.get(k) : "칸" + (k + 1);
                        cols.add(col);
                        file.append(i + 1).append('\t').append(col).append('\t').append(vx).append('\t').append(vy).append('\n');
                    }
                }
            } else {
                cols.add(x == null ? "새것에만 있음" : (y == null ? "기준에만 있음" : "줄"));
                file.append(i + 1).append('\t').append(cols.get(0)).append('\t').append(x == null ? "" : x).append('\t')
                        .append(y == null ? "" : y).append('\n');
            }
            if (shown.size() < 20) {
                shown.add((i + 1) + "(" + String.join("·", cols) + ")");
            }
        }
        Files.writeString(fresh.resolve("diff_" + n.replace(".csv", "").replace(".txt", "") + ".tsv"), file.toString(),
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        out.println("다름 " + n + ": 줄 " + la.size() + "·" + lb.size() + ", 다른 줄 " + count + ", 처음 " + String.join(", ", shown));
    }

    /** 줄끝 LF로 나눈 줄(마지막 빈 조각 빼고). 따옴표 안 줄바꿈이 있는 줄은 두 줄로 보인다(차이를 찾는 데만 쓴다). */
    private static List<String> lines(Path p) throws IOException {
        String t = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        List<String> out = new ArrayList<>(Arrays.asList(t.split("\n", -1)));
        if (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
            out.remove(out.size() - 1);
        }
        return out;
    }
}
