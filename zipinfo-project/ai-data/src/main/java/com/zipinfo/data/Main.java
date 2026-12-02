package com.zipinfo.data;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Window;
import com.zipinfo.data.replay.Inputs;
import com.zipinfo.data.replay.ReplayBuild;
import com.zipinfo.data.clean.CodegoHistory;
import com.zipinfo.data.clean.FrozenJibun;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.raw.SnapshotZip;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 실제 자료 층 2단계 명령(설계 b판 2.6). 화면에는 수, 해시, 줄 번호, 칸 이름만 낸다. 거래 줄·이름·주소는 내지 않는다.
 * <ul>
 * <li>{@code build --snap <zip> --codes <txt> --listings <csv> --history <csv> --juso <csv> --out <폴더>}:
 *     새 폴더에 다섯 파일(재생 파일 셋, cancels_v1.csv, summary_v1.txt)을 쓴다. 폴더가 이미 있으면 멈춘다.
 *     쓰는 동안은 {@code <폴더>.part}에 쓰고 다 쓴 뒤 이름을 바꾼다. 멈추면 결과 폴더는 생기지 않는다(.part도 지운다).
 *     위 폴더가 없으면 만든다.</li>
 * <li>{@code compare <기준 폴더> <새 폴더>}: 다섯 이름의 파일을 바이트로 댄다. 기준에 없는 파일은 건너뛴다.
 *     다르면 다른 줄 수와 처음 스무 줄의 줄 번호·칸 이름을 화면에 낸다. 값까지 든 목록은 새 폴더의 차이_*.tsv에 쓴다(보내지 않는다).</li>
 * </ul>
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        System.exit(run(args, out));
    }

    public static int run(String[] args, PrintStream out) {
        try {
            if (args.length >= 1 && args[0].equals("build")) {
                return build(options(Arrays.copyOfRange(args, 1, args.length)), out);
            }
            if (args.length == 3 && args[0].equals("compare")) {
                return compare(Path.of(args[1]), Path.of(args[2]), out);
            }
            out.println("쓰는 법: build --snap <zip> --codes <txt> --listings <csv> --history <csv> --juso <csv> --out <폴더>"
                    + " | compare <기준 폴더> <새 폴더>");
            return 2;
        } catch (Stop e) {
            out.println("멈춤: " + e.getMessage());
            return 1;
        } catch (IOException e) {
            out.println("멈춤(파일): " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    private static Map<String, String> options(String[] a) {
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
        for (String k : List.of("snap", "codes", "listings", "history", "juso", "out")) {
            if (!m.containsKey(k)) {
                throw new Stop("--" + k + "이 없다");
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
        Window w = DataFiles.WINDOW_V1;
        Path snap = Path.of(o.get("snap"));
        Path codesFile = Path.of(o.get("codes"));
        Path listings = Path.of(o.get("listings"));
        Path historyFile = Path.of(o.get("history"));
        Path jusoFile = Path.of(o.get("juso"));
        List<String> codes = Inputs.codes(codesFile);
        List<String> months = Inputs.months(w);
        CodegoHistory hist = CodegoHistory.load(historyFile, w);
        FrozenJibun juso = FrozenJibun.load(jusoFile);
        List<String> areas = Inputs.areas(listings);
        ReplayBuild.Counts c;
        try (SnapshotZip raw = new SnapshotZip(snap)) {
            c = ReplayBuild.run(raw, hist, codes, months, juso, areas, part);
        } catch (RuntimeException | IOException e) {
            deleteTree(part);
            throw e;
        }
        List<String[]> inputs = new ArrayList<>();
        inputs.add(new String[] {"snap", ReplayBuild.sha256(snap)});
        inputs.add(new String[] {"codes", ReplayBuild.sha256(codesFile)});
        inputs.add(new String[] {"listings", ReplayBuild.sha256(listings)});
        inputs.add(new String[] {"history", ReplayBuild.sha256(historyFile)});
        inputs.add(new String[] {"juso", Files.exists(jusoFile) ? ReplayBuild.sha256(jusoFile) : "없음"});
        ReplayBuild.writeSummary(part.resolve("summary_v1.txt"), ReplayBuild.summary(inputs, w.first(), w.last(), c));
        retry(() -> Files.move(part, dir, StandardCopyOption.ATOMIC_MOVE));
        long skip = c.cancelSkip.values().stream().mapToLong(Long::longValue).sum();
        out.println("묶음 " + c.bundles + ", 쪽 " + c.pages + ", 받은 " + c.items + ", 남긴 " + c.kept + ", 뺀 " + c.dropped
                + ", 못 정함 " + c.unresolved + ", 해제 줄 " + c.cancels + "(열쇠 못 만듦 " + skip + "), 유효성 " + c.validityRows);
        for (String line : ReplayBuild.hashLines(dir)) {
            out.println(line);
        }
        return 0;
    }

    /** 멈춘 build가 남긴 .part 폴더를 지운다(이 명령이 만든 폴더뿐이다). */
    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                retry(() -> Files.deleteIfExists(p));
            }
        }
    }

    interface FileStep {
        void run() throws IOException;
    }

    static final int TRIES = 20;

    /**
     * 폴더 이름 바꾸기와 지우기. Windows에서는 다른 프로그램(바이러스 검사 같은 것)이 방금 쓴 파일을 잠깐 잡고 있으면
     * 거절될 수 있어, 0.5초씩 쉬며 스무 번(10초)까지 다시 한다. 없는 파일, 이미 있는 이름, 원자 이동 못 함은 바로 멈춘다.
     */
    static void retry(FileStep step) throws IOException {
        for (int i = 1; ; i++) {
            try {
                step.run();
                return;
            } catch (NoSuchFileException | FileAlreadyExistsException | AtomicMoveNotSupportedException e) {
                throw e;
            } catch (FileSystemException e) {
                if (i >= TRIES) {
                    throw e;
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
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
        Files.writeString(fresh.resolve("차이_" + n.replace(".csv", "").replace(".txt", "") + ".tsv"), file.toString(),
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
