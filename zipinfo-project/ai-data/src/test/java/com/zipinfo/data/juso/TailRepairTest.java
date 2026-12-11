package com.zipinfo.data.juso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.data.Alerts;
import com.zipinfo.data.clean.FrozenJibun;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.TestClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 쌓는 주소 파일의 깨진 꼬리(7-0 설계 d판 5절, 시험 R1~R3). 끊김은 덧붙인 바이트의 앞머리만 남는 것으로 흉내 낸다. */
class TailRepairTest {
    static final Path FROZEN_ROAD = Path.of("../../experiment/frozen/juso_road_v1.csv");
    static final Path FROZEN_JIBUN = Path.of("../../experiment/frozen/juso_jibun_v1.csv");

    @TempDir
    Path tmp;
    FakeJuso srv;
    final TestClock clock = TestClock.kst3am();

    @BeforeEach
    void serve() throws IOException {
        // 검색어 끝 "#수"만큼 결과를 준다(0이면 0건)
        srv = new FakeJuso(q -> FakeJuso.pages(Integer.parseInt(q.keyword().substring(q.keyword().indexOf('#') + 1))).reply(q));
    }

    @AfterEach
    void stop() {
        srv.close();
    }

    JusoClient client() {
        return new JusoClient(new Http(Duration.ofSeconds(5), Duration.ofSeconds(5)), srv.url(), FakeJuso.KEY, List.of(0, 0),
                ms -> { }, () -> { });
    }

    JusoPager pager() {
        return new JusoPager(clock, ms -> { }, 0);
    }

    /** 검색어마다 한 번씩 덧붙인다(일꾼·make와 같은 길). 돌려주는 것: 덧붙인 뒤마다 파일 길이. */
    List<Integer> appendAll(Path f, List<String> header, Map<String, JusoClient.Form> forms, int... totals) throws Exception {
        Files.createDirectories(f.toAbsolutePath().getParent());
        List<Integer> ends = new ArrayList<>();
        for (int i = 0; i < totals.length; i++) {
            JusoPager.append(f, header, pager().fetch(client(), "가상 검색어 " + i + "#" + totals[i], forms));
            ends.add((int) Files.size(f));
        }
        return ends;
    }

    static void load(Path f, boolean road) throws IOException {
        if (road) {
            AddressBook.load(f);
        } else {
            FrozenJibun.load(f);
        }
    }

    static long count(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.count();
        }
    }

    /**
     * 끝 묶음 안의 끊는 자리: 줄 경계 앞뒤, 줄 앞 세 바이트(검색어 칸), 13바이트마다. 끊을 때마다 파일 이름을 달리한다
     * (Windows에서 방금 바꾼 파일을 곧바로 다시 쓰지 않게).
     */
    static List<Integer> cutsIn(byte[] all, int from) {
        java.util.TreeSet<Integer> s = new java.util.TreeSet<>();
        for (int i = from + 1; i < all.length; i++) {
            boolean edge = all[i - 1] == '\n' || all[i] == '\n' || all[i - 2] == '\n' || all[i - 3] == '\n';
            if (edge || i % 13 == 0 || i == from + 1 || i == all.length - 1) {
                s.add(i);
            }
        }
        return new ArrayList<>(s);
    }

    @Test
    void everyCutInsideTheLastGroupGoesBackToTheGroupBefore() throws Exception {
        int k = 0;
        for (boolean road : new boolean[] {true, false}) {
            List<String> header = road ? AddressBook.HEADER : FrozenJibun.HEADER;
            Map<String, JusoClient.Form> forms = road ? JusoClient.ROAD : JusoClient.JIBUN;
            for (int[] totals : new int[][] {{2, 0, 3}, {3, 2, 0}, {1, 101}}) {
                k++;
                Path whole = tmp.resolve("whole" + k + ".csv");
                List<Integer> ends = appendAll(whole, header, forms, totals);
                byte[] all = Files.readAllBytes(whole);
                int before = ends.get(ends.size() - 2);
                Path root = tmp.resolve("root" + k);
                Path copies = root.resolve("failed").resolve("juso");
                Path dir = Files.createDirectories(root.resolve("juso"));
                ByteArrayOutputStream screen = new ByteArrayOutputStream();
                String where = road ? "service" : "make";
                TailRepair repair = new TailRepair(copies, root, clock, where, new PrintStream(screen, true, StandardCharsets.UTF_8));
                List<Integer> cuts = cutsIn(all, before);
                assertTrue(cuts.size() >= 5, "끊는 자리가 다섯 넘게 있다");
                for (int cut : cuts) {
                    Path f = dir.resolve("c" + cut + ".csv");
                    Files.write(f, Arrays.copyOf(all, cut));
                    assertNotNull(TailRepair.inspect(f, header), "cut " + cut);
                    assertArrayEquals(Arrays.copyOf(all, cut), Files.readAllBytes(f), "inspect는 읽기만 한다");
                    TailRepair.Result r = repair.fix(f, header);
                    assertTrue(r.repaired(), "cut " + cut);
                    assertArrayEquals(Arrays.copyOf(all, before), Files.readAllBytes(f), "cut " + cut);
                    assertEquals(cut - before, r.cutBytes());
                    assertEquals(f.getFileName() + ".20261203T030000", r.copy());
                    assertArrayEquals(Arrays.copyOf(all, cut), Files.readAllBytes(copies.resolve(r.copy())), "사본은 원본 그대로");
                    load(f, road);
                }
                // 묶음 끝에서 끊긴 파일은 온전하다: 바이트 그대로, 사본·알림 없음
                for (int cut : List.of(before, all.length)) {
                    Path f = dir.resolve("whole_" + cut + ".csv");
                    Files.write(f, Arrays.copyOf(all, cut));
                    assertNull(TailRepair.inspect(f, header));
                    assertFalse(repair.fix(f, header).repaired());
                    assertArrayEquals(Arrays.copyOf(all, cut), Files.readAllBytes(f));
                }
                assertEquals(cuts.size(), count(copies));
                List<List<String>> alerts = Alerts.read(root);
                assertEquals(cuts.size(), alerts.size(), "자를 때마다 알림 한 줄");
                assertTrue(alerts.stream().allMatch(a -> a.get(0).equals("2026-12-03T03:00:00") && a.get(1).equals(where)
                        && a.get(2).equals("REPAIRED") && a.get(3).matches(
                        "c[0-9]+\\.csv의 깨진 꼬리를 잘라 냈다\\([0-9]+바이트, [0-9]+줄\\)\\. 사본: failed/juso/c[0-9]+\\.csv\\.20261203T030000")),
                        "알림 줄 꼴");
                assertEquals(cuts.size(), screen.toString(StandardCharsets.UTF_8).lines()
                        .filter(l -> l.startsWith("주소 쌓는 파일 c") && l.contains(".csv의 깨진 꼬리를 잘라 냈다(")).count());
                try (Stream<Path> s = Files.list(dir)) {
                    assertEquals(0, s.filter(p -> p.getFileName().toString().endsWith(".tmp")).count(), "임시 파일이 남지 않는다");
                }
            }
        }
    }

    @Test
    void aFirstAppendCutInsideTheHeaderLeavesTheHeaderOnlyAndAnEmptyFileIsLeftAlone() throws Exception {
        Path whole = tmp.resolve("whole.csv");
        appendAll(whole, AddressBook.HEADER, JusoClient.ROAD, 2);
        byte[] all = Files.readAllBytes(whole);
        byte[] head = PyCsv.line(AddressBook.HEADER).getBytes(StandardCharsets.UTF_8);
        Path root = tmp.resolve("root");
        TailRepair repair = new TailRepair(root.resolve("failed/juso"), root, clock, "service", null);
        // 머리줄 안(앞·가운데·끝 바로 앞)과 첫 묶음 안에서 끊김. 같은 이름을 같은 초에 여러 번 고쳐 사본 이름 겹침도 본다
        Path f = tmp.resolve("juso_road.csv");
        List<Integer> cuts = List.of(1, 2, head.length / 2, head.length - 1, head.length + 1, head.length + 5, all.length - 1);
        for (int cut : cuts) {
            Files.write(f, Arrays.copyOf(all, cut));
            TailRepair.Result r = repair.fix(f, AddressBook.HEADER);
            assertTrue(r.repaired(), "cut " + cut);
            assertArrayEquals(head, Files.readAllBytes(f), "cut " + cut);
            assertEquals(0, AddressBook.load(f).size());
        }
        assertEquals(cuts.size(), count(root.resolve("failed/juso")), "같은 초의 사본은 -2, -3…으로 겹치지 않는다");
        assertTrue(Files.exists(root.resolve("failed/juso/juso_road.csv.20261203T030000-" + cuts.size())));
        Files.write(f, head);
        assertFalse(repair.fix(f, AddressBook.HEADER).repaired(), "머리줄만 있는 파일은 온전하다");
        // 빈 파일(열고 쓰기 전에 끊김)은 깨진 것이 아니다: 덧붙이기가 머리줄부터 쓰고, 지번 읽기는 빈 표로 읽는다
        Files.write(f, new byte[0]);
        long copies = count(root.resolve("failed/juso"));
        assertNull(TailRepair.inspect(f, AddressBook.HEADER));
        assertFalse(repair.fix(f, AddressBook.HEADER).repaired());
        assertEquals(0, Files.size(f));
        assertEquals(copies, count(root.resolve("failed/juso")));
        // 머리줄의 앞머리가 아니면 고치지 않는다
        Files.write(f, "query,XX".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> repair.fix(f, AddressBook.HEADER));
    }

    @Test
    void aBrokenMiddleGroupOrHeaderIsNotCutAndTheFileStaysAsItWas() throws Exception {
        Path whole = tmp.resolve("whole.csv");
        List<Integer> ends = appendAll(whole, AddressBook.HEADER, JusoClient.ROAD, 2, 3, 1);
        byte[] all = Files.readAllBytes(whole);
        Path root = tmp.resolve("root");
        Path copies = root.resolve("failed/juso");
        TailRepair repair = new TailRepair(copies, root, clock, "service", null);
        Path f = tmp.resolve("juso_road.csv");
        // 가운데 묶음(3건)의 끝 줄을 뺀다(앞머리만 남은 모자란 묶음)
        String text = new String(all, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("(?<=\n)")));
        assertEquals(1 + 2 + 3 + 1, lines.size());
        lines.remove(5);
        byte[] shortMiddle = String.join("", lines).getBytes(StandardCharsets.UTF_8);
        // 가운데 줄의 글자가 깨짐(UTF-8이 아님)
        byte[] badByte = all.clone();
        badByte[ends.get(0) + 2] = (byte) 0xFF;
        // 머리줄이 다름
        byte[] badHeader = all.clone();
        badHeader[0] = 'Q';
        for (byte[] b : List.of(shortMiddle, badByte, badHeader)) {
            Files.write(f, b);
            IOException e = assertThrows(IOException.class, () -> repair.fix(f, AddressBook.HEADER));
            assertTrue(e.getMessage().startsWith("juso_road.csv: "), e.getMessage());
            assertThrows(IOException.class, () -> TailRepair.inspect(f, AddressBook.HEADER));
            assertArrayEquals(b, Files.readAllBytes(f), "바이트 그대로");
        }
        Files.write(f, shortMiddle);
        assertEquals("juso_road.csv: 가운데 검색어 묶음이 깨졌다(2번째 묶음). 고치지 않는다",
                assertThrows(IOException.class, () -> repair.fix(f, AddressBook.HEADER)).getMessage());
        assertEquals(0, count(copies), "사본이 없다");
        assertEquals(List.of(), Alerts.read(root), "알림이 없다");
        // 모자란 묶음 뒤에 다른 검색어의 잘린 줄: 한 번의 덧붙이기가 아니라 자르지 않는다
        Files.write(f, Arrays.copyOf(shortMiddle, shortMiddle.length - 3));
        assertEquals("juso_road.csv: 잘린 끝 줄이 모자란 끝 묶음에 이어지지 않는다. 고치지 않는다",
                assertThrows(IOException.class, () -> repair.fix(f, AddressBook.HEADER)).getMessage());
        // 끝 묶음의 가운데 줄이 빠짐(차례 1, 3): 앞머리가 아니라 자르지 않는다
        List<String> hole = new ArrayList<>(Arrays.asList(new String(Arrays.copyOf(all, ends.get(1)), StandardCharsets.UTF_8)
                .split("(?<=\n)")));
        hole.remove(4);
        Files.writeString(f, String.join("", hole), StandardCharsets.UTF_8);
        assertEquals("juso_road.csv: 끝 검색어 묶음의 꼴이 틀렸다(2번째 묶음). 고치지 않는다",
                assertThrows(IOException.class, () -> repair.fix(f, AddressBook.HEADER)).getMessage());
        // 끝 묶음이 넘침(끝 줄이 두 번)
        List<String> twice = new ArrayList<>(Arrays.asList(text.split("(?<=\n)")));
        twice.add(twice.get(twice.size() - 1));
        Files.writeString(f, String.join("", twice), StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> repair.fix(f, AddressBook.HEADER));
        assertEquals(0, count(copies));
        assertEquals(List.of(), Alerts.read(root));
    }

    @Test
    void anIntactFileIsUntouchedAndTheFrozenSeedsAreIntact() throws Exception {
        Path f = tmp.resolve("juso_road.csv");
        appendAll(f, AddressBook.HEADER, JusoClient.ROAD, 2, 0, 3);
        byte[] before = Files.readAllBytes(f);
        Path root = tmp.resolve("root");
        TailRepair repair = new TailRepair(root.resolve("failed/juso"), root, clock, "service", null);
        assertFalse(repair.fix(f, AddressBook.HEADER).repaired());
        assertArrayEquals(before, Files.readAllBytes(f));
        assertFalse(Files.exists(root), "사본 폴더도 알림 파일도 만들지 않는다");
        assertFalse(repair.fix(tmp.resolve("none.csv"), AddressBook.HEADER).repaired(), "파일이 없으면 할 일이 없다");
        // 얼린 두 파일(서버의 처음 값)은 온전하다고 본다
        assertNull(TailRepair.inspect(FROZEN_ROAD, AddressBook.HEADER));
        assertNull(TailRepair.inspect(FROZEN_JIBUN, FrozenJibun.HEADER));
    }

    /** 칸에 쉼표·따옴표·줄바꿈이 든 결과(PyCsv.line이 따옴표로 싼다)의 줄바꿈은 줄끝이 아니다. */
    @Test
    void aNewlineInsideQuotesIsNotALineEnd() throws Exception {
        List<String> header = AddressBook.HEADER;
        Path f = tmp.resolve("juso_road.csv");
        JusoPager.append(f, header, List.of(row("가", 1, "1", "첫\n줄, \"둘\"", header.size())));
        int mid = (int) Files.size(f);
        JusoPager.append(f, header, List.of(row("나", 1, "2", "셋\n넷", header.size()), row("나", 2, "2", "다섯\n", header.size())));
        byte[] all = Files.readAllBytes(f);
        assertNull(TailRepair.inspect(f, header), "가운데와 끝 묶음의 따옴표 안 줄바꿈");
        assertEquals(2, AddressBook.load(f).size());
        Path root = tmp.resolve("root");
        TailRepair repair = new TailRepair(root.resolve("failed/juso"), root, clock, "service", null);
        assertFalse(repair.fix(f, header).repaired());
        // 끝 묶음의 따옴표 안 줄바꿈 바로 뒤에서 끊김
        byte[] needle = "셋\n".getBytes(StandardCharsets.UTF_8);
        int at = indexOf(all, needle, mid);
        assertTrue(at > mid);
        Files.write(f, Arrays.copyOf(all, at + needle.length));
        assertTrue(repair.fix(f, header).repaired());
        assertArrayEquals(Arrays.copyOf(all, mid), Files.readAllBytes(f));
        assertEquals(1, AddressBook.load(f).size());
    }

    static int indexOf(byte[] hay, byte[] needle, int from) {
        for (int i = from; i + needle.length <= hay.length; i++) {
            if (Arrays.equals(hay, i, i + needle.length, needle, 0, needle.length)) {
                return i;
            }
        }
        return -1;
    }

    static List<String> row(String q, int seq, String total, String value, int width) {
        List<String> r = new ArrayList<>(List.of(q, "1", String.valueOf(seq), "2026-12-03T03:00:00+09:00", total, value));
        while (r.size() < width) {
            r.add("");
        }
        return r;
    }

    @Test
    void theReadOnlyOpenRefusesABrokenTailAndTheServeOpenRepairsIt() throws Exception {
        Path whole = tmp.resolve("whole.csv");
        List<Integer> ends = appendAll(whole, AddressBook.HEADER, JusoClient.ROAD, 2, 3);
        byte[] all = Files.readAllBytes(whole);
        Path root = tmp.resolve("root");
        Path f = root.resolve("juso").resolve("juso_road.csv");
        Files.createDirectories(f.getParent());
        // 마지막 칸 안에서 끊김: 칸 수가 맞아 AddressBook.load만으로는 넘어간다
        byte[] broken = Arrays.copyOf(all, all.length - 3);
        Files.write(f, broken);
        AddressBook.load(f);
        IOException e = assertThrows(IOException.class, () -> LiveAddress.open(f, null, client(), pager()));
        assertEquals("juso_road.csv의 꼬리가 깨졌다(3줄). 덧붙이는 쪽이 다음에 열 때 고친다", e.getMessage());
        assertArrayEquals(broken, Files.readAllBytes(f), "읽기만 길은 고치지 않는다");
        assertFalse(Files.exists(Alerts.file(root)));
        boolean posix = Files.getFileAttributeView(f, java.nio.file.attribute.PosixFileAttributeView.class) != null;
        if (posix) {
            Files.setPosixFilePermissions(f, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        }
        LiveAddress a = LiveAddress.openRepairing(f, null, this::client, pager(),
                new TailRepair(root.resolve("failed/juso"), root, clock, "service", null));
        if (posix) {
            assertEquals("rw-r--r--", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(f)),
                    "고친 파일은 원래 권한을 지킨다(임시 파일의 0600을 따르지 않는다)");
        }
        assertEquals(1, a.size());
        assertArrayEquals(Arrays.copyOf(all, ends.get(0)), Files.readAllBytes(f));
        assertEquals(1, Alerts.read(root).size());
        // 고친 뒤 잘린 검색어를 다시 부르면 다시 쌓인다
        assertEquals(3, a.lookup("가상 검색어 1#3").size());
        assertArrayEquals(all, Files.readAllBytes(f), "같은 시각이라 바이트까지 같다");
        assertNotNull(LiveAddress.open(f, null, client(), pager()));
    }

    @Test
    void makesJibunOpenRepairsThenReads() throws Exception {
        Path whole = tmp.resolve("whole.csv");
        List<Integer> ends = appendAll(whole, FrozenJibun.HEADER, JusoClient.JIBUN, 2, 3);
        byte[] all = Files.readAllBytes(whole);
        Path root = tmp.resolve("root");
        Path f = root.resolve("juso").resolve("juso_jibun.csv");
        Files.createDirectories(f.getParent());
        Files.write(f, Arrays.copyOf(all, ends.get(0) + 7));
        assertThrows(com.zipinfo.data.Stop.class, () -> LiveJibun.open(f, this::client, pager()), "고치지 않는 길은 지금처럼 멈춘다");
        LiveJibun j = LiveJibun.open(f, this::client, pager(), new TailRepair(root.resolve("failed/juso"), root, clock, "make", null));
        assertArrayEquals(Arrays.copyOf(all, ends.get(0)), Files.readAllBytes(f));
        int before = srv.calls("가상 검색어 1#3");
        assertEquals(3, j.lookup("가상 검색어 1#3").size());
        assertEquals(before + 1, srv.calls("가상 검색어 1#3"), "잘린 검색어는 다시 부른다");
        assertArrayEquals(all, Files.readAllBytes(f), "같은 시각이라 바이트까지 같다");
    }
}
