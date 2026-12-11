package com.zipinfo.data.juso;

import com.zipinfo.data.Alerts;
import com.zipinfo.data.FileOps;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.clean.PyText;
import com.zipinfo.data.fetch.CallLog;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 쌓는 도로명주소 파일의 깨진 꼬리 고치기(7-0 설계 d판 5절). {@link JusoPager#append}는 검색어 하나의 결과를 한 번에 덧붙이므로,
 * 쓰다 죽으면 끝 묶음 하나만 모자란다(덧붙인 바이트의 앞머리만 남는다). 그 꼴일 때만 고친다.
 * <ul>
 * <li>자르는 때: 파일 끝이 줄바꿈이 아님(잘린 끝 줄), 또는 끝 묶음이 모자람(줄 꼴과 결과 수·차례가 맞고 결과 줄이 적힌 결과 수보다 적음).
 *     둘 다면 잘린 끝 줄이 끝 묶음의 검색어로 이어져야 한다(한 번의 덧붙이기). 머리줄을 다 쓰지 못했으면 머리줄만 남긴다.</li>
 * <li>자르기 전에 원본을 사본 폴더({@code <자료 뿌리>/failed/juso/})에 베끼고, 자른 뒤 알림 줄(REPAIRED)을 남긴다.</li>
 * <li>그 밖의 꼴(가운데 묶음이 깨짐, 끝 묶음의 줄 꼴이 틀리거나 결과가 넘침, 머리줄이 다름)은 자르지 않고 IOException이다.</li>
 * <li>온전한 파일은 읽기만 한다(바이트 그대로, 사본·알림 없음). 얼린 파일을 읽는 AddressBook·FrozenJibun은 바꾸지 않는다.</li>
 * </ul>
 * 덧붙이는 쪽과 함께 돌지 않는 때에만 부른다: 일꾼은 serve가 켜질 때, make는 잠금 안에서.
 */
public final class TailRepair {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");

    /** 고친 결과. repaired가 false면 아무것도 하지 않았다. */
    public record Result(boolean repaired, long cutBytes, int cutLines, String copy) {}

    /** 살필 결과: 남길 바이트 수(온전하면 파일 길이), 잘라 낼 줄 수(깨진 꼬리 포함). */
    record Plan(long keep, int cutLines, boolean headerOnly) {}

    private final Path copyDir;
    private final Path alertsRoot;
    private final Clock clock;
    private final String where;
    private final PrintStream out;

    /**
     * @param copyDir 원본 사본 폴더(failed/juso)
     * @param alertsRoot 알림 줄을 쓸 자료 뿌리
     * @param where 알림 줄의 곳(make·import·service)
     * @param out 화면(없으면 null)
     */
    public TailRepair(Path copyDir, Path alertsRoot, Clock clock, String where, PrintStream out) {
        this.copyDir = copyDir;
        this.alertsRoot = alertsRoot;
        this.clock = clock;
        this.where = where;
        this.out = out;
    }

    /** 고친다. 파일이 없으면 할 일이 없다. */
    public Result fix(Path file, List<String> header) throws IOException {
        if (!Files.exists(file)) {
            return new Result(false, 0, 0, null);
        }
        byte[] bytes = Files.readAllBytes(file);
        Plan p = plan(bytes, header, file.getFileName().toString());
        if (p.keep() == bytes.length && !p.headerOnly()) {
            return new Result(false, 0, 0, null);
        }
        Files.createDirectories(copyDir);
        String stamp = ZonedDateTime.now(clock.withZone(CallLog.KST)).format(STAMP);
        Path copy = copyDir.resolve(file.getFileName() + "." + stamp);
        for (int i = 2; Files.exists(copy); i++) {
            copy = copyDir.resolve(file.getFileName() + "." + stamp + "-" + i);
        }
        Files.copy(file, copy);
        byte[] kept = p.headerOnly() ? PyCsv.line(header).getBytes(StandardCharsets.UTF_8) : java.util.Arrays.copyOf(bytes, (int) p.keep());
        Path parent = file.toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(parent, file.getFileName() + ".", ".tmp");
        try {
            Files.write(tmp, kept);
            try (var ch = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) {
                ch.force(true);
            }
            keepPermissions(file, tmp);
            Path t = tmp;
            FileOps.retry(() -> Files.move(t, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
        } finally {
            Files.deleteIfExists(tmp);
        }
        long cut = bytes.length - (p.headerOnly() ? 0 : p.keep());
        String text = file.getFileName() + "의 깨진 꼬리를 잘라 냈다(" + cut + "바이트, " + p.cutLines() + "줄). 사본: failed/juso/"
                + copy.getFileName();
        Alerts.append(alertsRoot, clock, where, "REPAIRED", text);
        if (out != null) {
            out.println("주소 쌓는 파일 " + text);
        }
        return new Result(true, cut, p.cutLines(), copy.getFileName().toString());
    }

    /** 읽기만: 온전하면 null, 고칠 수 있게 깨졌으면 그 글, 가운데가 깨졌으면 IOException. 파일이 없으면 null. */
    public static String inspect(Path file, List<String> header) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        byte[] bytes = Files.readAllBytes(file);
        Plan p = plan(bytes, header, file.getFileName().toString());
        if (p.keep() == bytes.length && !p.headerOnly()) {
            return null;
        }
        return file.getFileName() + "의 꼬리가 깨졌다(" + p.cutLines() + "줄). 덧붙이는 쪽이 다음에 열 때 고친다";
    }

    /** 남길 곳을 정한다. 가운데 묶음이 깨졌으면 IOException. */
    static Plan plan(byte[] bytes, List<String> header, String name) throws IOException {
        if (bytes.length == 0) {
            // 빈 파일은 깨진 것이 아니다: 덧붙이기가 머리줄부터 쓰고, 지번 읽기는 빈 표로 읽는다.
            return new Plan(0, 0, false);
        }
        byte[] head = PyCsv.line(header).getBytes(StandardCharsets.UTF_8);
        int firstNl = indexOf(bytes, 0);
        if (firstNl < 0) {
            // 머리줄도 다 쓰지 못한 파일(처음 덧붙이기에서 죽음): 머리줄의 앞머리일 때만 머리줄만 남긴다.
            if (bytes.length <= head.length && java.util.Arrays.equals(bytes, 0, bytes.length, head, 0, bytes.length)) {
                return new Plan(0, 1, true);
            }
            throw new IOException(name + ": 머리줄이 다르다");
        }
        if (firstNl + 1 != head.length || !java.util.Arrays.equals(bytes, 0, head.length, head, 0, head.length)) {
            throw new IOException(name + ": 머리줄이 다르다");
        }
        // 온전한 줄들(줄끝 LF 포함)과 그 시작 자리. 따옴표 안의 줄바꿈은 줄끝이 아니다(PyCsv.line이 그런 칸을 따옴표로 싼다).
        List<long[]> spans = new ArrayList<>();
        int start = head.length;
        while (start < bytes.length) {
            int nl = recordEnd(bytes, start);
            if (nl < 0) {
                break;
            }
            spans.add(new long[] {start, nl + 1});
            start = nl + 1;
        }
        boolean partial = start < bytes.length;
        // 묶음: 같은 검색어가 이어진 줄들
        List<Group> groups = new ArrayList<>();
        for (long[] sp : spans) {
            List<String> row = row(bytes, (int) sp[0], (int) sp[1], header.size());
            String q = row == null ? null : row.get(0);
            Group g = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (g == null || row == null || g.bad || !q.equals(g.query)) {
                g = new Group(q, sp[0]);
                groups.add(g);
            }
            g.add(row);
        }
        for (int i = 0; i < groups.size() - 1; i++) {
            if (groups.get(i).state() != State.OK) {
                throw new IOException(name + ": 가운데 검색어 묶음이 깨졌다(" + (i + 1) + "번째 묶음). 고치지 않는다");
            }
        }
        Group last = groups.isEmpty() ? null : groups.get(groups.size() - 1);
        State ls = last == null ? State.OK : last.state();
        if (ls == State.BAD) {
            throw new IOException(name + ": 끝 검색어 묶음의 꼴이 틀렸다(" + groups.size() + "번째 묶음). 고치지 않는다");
        }
        long keep = start;
        int cutLines = partial ? 1 : 0;
        if (ls == State.SHORT) {
            if (partial && !continues(bytes, (int) last.start, start)) {
                throw new IOException(name + ": 잘린 끝 줄이 모자란 끝 묶음에 이어지지 않는다. 고치지 않는다");
            }
            keep = last.start;
            cutLines += last.lines;
        }
        return new Plan(keep, cutLines, false);
    }

    /** 묶음 상태: 온전함, 모자람(덧붙이다 끊김), 틀림. */
    enum State { OK, SHORT, BAD }

    private static final class Group {
        final String query;
        final long start;
        int lines;
        int results;
        boolean emptyRow;
        BigInteger total;
        boolean bad;

        Group(String query, long start) {
            this.query = query;
            this.start = start;
        }

        void add(List<String> row) {
            lines++;
            if (row == null) {
                bad = true;
                return;
            }
            BigInteger t = PyText.readDigits(row.get(4));
            if (t == null || (total != null && !total.equals(t))) {
                bad = true;
                return;
            }
            total = t;
            if (row.get(2).isEmpty()) {
                emptyRow = true;
            } else {
                results++;
                // 차례는 쪽을 넘어 1부터 이어 센다(JusoPager.fetch). 앞머리만 남은 묶음도 1..k다.
                if (!row.get(2).equals(String.valueOf(results))) {
                    bad = true;
                }
            }
        }

        State state() {
            if (bad || total == null) {
                return State.BAD;
            }
            if (total.signum() == 0) {
                return lines == 1 && emptyRow && results == 0 ? State.OK : State.BAD;
            }
            if (emptyRow) {
                return State.BAD;
            }
            int c = BigInteger.valueOf(results).compareTo(total);
            return c == 0 ? State.OK : c < 0 ? State.SHORT : State.BAD;
        }
    }

    /**
     * 잘린 끝 줄(partialStart~끝)이 groupStart 줄의 첫 칸(검색어와 뒤 쉼표)으로 이어지는가: 그 첫 칸의 앞머리이거나 그것으로 시작한다.
     * 따옴표로 싼 검색어도 바이트로 대므로 그대로 맞는다.
     */
    private static boolean continues(byte[] bytes, int groupStart, int partialStart) {
        int comma = -1;
        boolean quoted = false;
        for (int i = groupStart; i < bytes.length; i++) {
            if (bytes[i] == '"') {
                quoted = !quoted;
            } else if (bytes[i] == ',' && !quoted) {
                comma = i;
                break;
            }
        }
        if (comma < 0) {
            return false;
        }
        int fieldLen = comma - groupStart + 1;
        int partLen = bytes.length - partialStart;
        int n = Math.min(fieldLen, partLen);
        return java.util.Arrays.equals(bytes, partialStart, partialStart + n, bytes, groupStart, groupStart + n);
    }

    /** 한 줄(줄끝 포함)을 칸으로. 꼴이 틀리면(글자, 따옴표, 칸 수) null. */
    private static List<String> row(byte[] bytes, int from, int to, int width) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, from, to - from)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        List<List<String>> rows;
        try {
            rows = PyCsv.parse(text);
        } catch (RuntimeException e) {
            return null;
        }
        if (rows.size() != 1 || rows.get(0).size() != width || rows.get(0).get(0).isEmpty()) {
            return null;
        }
        return rows.get(0);
    }

    /** from에서 시작하는 줄의 끝 LF 자리(따옴표 안의 LF는 건너뛴다. 따옴표 겹침 ""은 두 번 뒤집혀 그대로다). 없으면 -1. */
    private static int recordEnd(byte[] b, int from) {
        boolean quoted = false;
        for (int i = from; i < b.length; i++) {
            if (b[i] == '"') {
                quoted = !quoted;
            } else if (b[i] == '\n' && !quoted) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 고친 파일이 원래 권한을 지키게 한다(7-0 설계 d판 5절). createTempFile은 POSIX에서 주인만 읽는 0600으로 만들고,
     * 판에 베끼는 Files.copy가 그 권한을 따라가기 때문이다. POSIX가 아니면(Windows) 할 일이 없다.
     */
    private static void keepPermissions(Path from, Path to) throws IOException {
        java.nio.file.attribute.PosixFileAttributeView v = Files.getFileAttributeView(from, java.nio.file.attribute.PosixFileAttributeView.class);
        if (v != null) {
            Files.setPosixFilePermissions(to, v.readAttributes().permissions());
        }
    }

    private static int indexOf(byte[] b, int from) {
        for (int i = from; i < b.length; i++) {
            if (b[i] == '\n') {
                return i;
            }
        }
        return -1;
    }
}
