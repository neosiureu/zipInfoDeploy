package com.zipinfo.data.version;

import static com.zipinfo.data.version.DiffTest.diff;
import static com.zipinfo.data.version.DiffTest.with;
import static com.zipinfo.data.version.Plan4LabTest.trade;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.Window;
import com.zipinfo.data.Main;
import com.zipinfo.data.Stop;
import com.zipinfo.data.fetch.FakeMolit;
import com.zipinfo.data.fetch.TestClock;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 판마다 창(5단계 d판 3절): 판 ID의 한국 날짜로 정하고, .part에 적고, 판을 열 때 그 창을 쓴다. */
class WindowLabTest {
    @TempDir
    Path tmp;

    static String run(String... args) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        Main.run(args, new PrintStream(buf, true, StandardCharsets.UTF_8), Map.of());
        return buf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** 300번째 부르기부터 일일 한도로 답한다. */
    static FakeMolit.Behavior quotaAfter300(Lab lab) {
        AtomicInteger n = new AtomicInteger();
        FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
        return q -> n.incrementAndGet() > 300
                ? FakeMolit.Reply.ok(FakeMolit.commonError("22", "LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR"))
                : normal.reply(q);
    }

    @Test
    void theWindowComesFromTheKoreanDateOfTheVersionId() {
        assertEquals(new Window("202312", "202611", 3), VersionWindow.forId("v20261204-031500"));
        assertEquals(new Window("202312", "202611", 3), VersionWindow.forId("v20261201-000000"), "달 첫날 0시도 그 달");
        assertEquals(new Window("202311", "202610", 3), VersionWindow.forId("v20261130-235959"), "11월 마지막 초는 얼린 창");
        assertEquals(new Window("202401", "202612", 3), VersionWindow.forId("v20270105-030000"), "해가 바뀜");
        assertEquals("202312~202611", VersionWindow.text(VersionWindow.forId("v20261204-031500")));
        assertEquals(new Window("202312", "202611", 3), VersionWindow.parse(" 202312~202611\n", "x"));
        assertThrows(Stop.class, () -> VersionWindow.parse("202312-202611", "x"));
        assertThrows(Stop.class, () -> VersionWindow.parse("202313~202611", "x"));
        assertThrows(Stop.class, () -> VersionWindow.parse(null, "x"));
    }

    @Test
    void aDecemberMakeFetchesTheNewMonthsAndOpensWithItsWindow() throws Exception {
        // 12/03 make: 창 202312~202611. 202611을 받고 202311은 받지 않는다. 판은 그 창으로 열리고, store는 V1과 대지 않는다.
        try (Lab lab = new Lab(tmp.resolve("lab"), Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            assertEquals(0, lab.make());
            String id = lab.current();
            String s = lab.screen();
            assertTrue(s.startsWith("새 판 " + id + " (창 202312~202611)\n"), s);
            assertTrue(s.contains("확인: 묶음(기대) 1080, 묶음(응답 있음) 1080, 묶음(완료 표시) 1080,"), s);
            assertTrue(lab.molit.rawQueries.stream().anyMatch(q -> q.contains("DEAL_YMD=202611")));
            assertTrue(lab.molit.rawQueries.stream().noneMatch(q -> q.contains("DEAL_YMD=202311")));
            Path v = lab.root.version(id);
            assertEquals("202312~202611", VersionInfo.read(v.resolve(VersionInfo.NAME)).fields.get("창"));
            assertTrue(Files.readString(v.resolve("summary_v1.txt"), StandardCharsets.UTF_8).contains("\n창\t202312~202611\n"));
            assertFalse(Files.exists(v.resolve(VersionWindow.FILE)), "다 만든 판에는 window.txt를 남기지 않는다(창은 version.txt에)");
            try (VersionStore store = VersionStore.open(lab.root.dir, Lab.REAL_HISTORY, AddressBook.empty(), x -> { })) {
                assertEquals(new Window("202312", "202611", 3), store.pin().data().window());
            }
            Path e = tmp.resolve("exp");
            Files.createDirectories(e.resolve("frozen/codego"));
            Files.copy(Lab.REAL_HISTORY, e.resolve("frozen/codego/codego_history_v1.csv"));
            Files.createDirectories(e.resolve("prep/out"));
            Files.writeString(e.resolve("prep/out/replay_trades_v1.csv"), "x\n", StandardCharsets.UTF_8);
            String st = run("store", "--root", lab.root.dir.toString(), "--experiment", e.toString());
            assertTrue(st.startsWith("판 " + id + "을 열었다: 창 202312~202611, 묶음 1080, 거래 "), st);
            assertTrue(st.contains("판의 창이 202311~202610가 아니라 DataFiles.load(실험 폴더)와 대지 않았다\n"), st);
            String l = run("list", "--root", lab.root.dir.toString());
            assertTrue(l.contains("- " + id + " [지금] | make | 창 202312~202611 | 받은 시각 "), l);
        }
    }

    @Test
    void aPartStartedOnTheLastDayIsResumedNextMonthWithItsOwnWindow() throws Exception {
        // 12/31 23:59:30 한국 시각에 만든 .part를 1월에 이어 받아도 창은 처음 것(202312~202611)이다
        try (Lab lab = Lab.b(tmp, new TestClock(Instant.parse("2026-12-31T14:59:30Z")))) {
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(quotaAfter300(lab));
            assertEquals(3, lab.make());
            String id = lab.root.parts().get(0);
            assertEquals("v20261231-235930", id);
            assertEquals("202312~202611\n", Files.readString(lab.root.part(id).resolve(VersionWindow.FILE), StandardCharsets.UTF_8));
            lab.screen();
            lab.molit.behavior(normal);
            lab.clock.advance(Duration.ofMinutes(1));
            assertEquals(new Window("202401", "202612", 3), VersionWindow.forId(Root.newId(lab.clock)), "새로 만들었다면 1월 창");
            assertEquals(0, lab.make());
            String s = lab.screen();
            assertTrue(s.startsWith("이어 받는 판 " + id + " (창 202312~202611)\n"), s);
            assertEquals(id, lab.current());
            assertEquals("202312~202611", VersionInfo.read(lab.root.version(id).resolve(VersionInfo.NAME)).fields.get("창"));
        }
    }

    @Test
    void aPartWithoutAWindowLeftByStep4CodeIsNotResumed() throws Exception {
        try (Lab lab = Lab.b(tmp)) {
            FakeMolit.Behavior normal = FakeMolit.serving(lab.pages);
            lab.molit.behavior(quotaAfter300(lab));
            assertEquals(3, lab.make());
            String old = lab.root.parts().get(0);
            Files.delete(lab.root.part(old).resolve(VersionWindow.FILE));   // 4단계 코드가 남긴 꼴
            assertTrue(run("list", "--root", lab.root.dir.toString()).contains("- " + old + ".part | 창 기록 없음 | 이어받기 대기: 일일 한도"));
            lab.screen();
            lab.molit.behavior(normal);
            lab.nextDay();
            int before = lab.molit.total.get();
            assertEquals(0, lab.make());
            String s = lab.screen();
            assertTrue(s.startsWith("창 기록이 없는 .part " + old + "는 잇지 않는다(새로 받는다)\n새 판 "), s);
            assertNotEquals(old, lab.current());
            assertEquals(648, lab.molit.total.get() - before, "처음부터 다시 받는다");
            assertEquals(List.of(old), lab.root.parts(), "옛 .part는 보관 정리에 맡긴다");
        }
    }

    @Test
    void importKeepsTheFrozenWindowAndDiffSplitsOnlyTheSharedMonths() throws Exception {
        try (Lab lab = Lab.b(tmp, TestClock.kstNov())) {
            DiffTest.put(lab, "apt_trade|22222|202311", List.of(trade(2023, 11, 5)));
            DiffTest.put(lab, "apt_trade|22222|202611", List.of(trade(2026, 11, 5)));
            assertEquals(0, lab.make());                                  // 11월: 창 202311~202610
            String v1 = lab.current();
            lab.clock.advance(Duration.ofDays(23));
            assertEquals(0, lab.make());                                  // 12월: 창 202312~202611
            String v2 = lab.current();
            String s = diff(lab, 0, v1, v2);
            assertTrue(s.contains("[원문] 묶음: 옛 648, 새 648, 옛에만 18, 새에만 18"), s);
            assertTrue(s.contains("가르는 달: 202312~202610(두 판 창이 겹치는 달), 그 밖 달의 줄 옛 1 새 1\n"), s);
            assertTrue(s.contains("[가르기] 셈 대기: API마다 두 식 맞음, 두 판 창이 달라 다섯 파일 대기와는 잇지 않는다\n"), s);
            // 12월 시계에서도 import는 얼린 원문의 창이다(11월 판의 원문을 들인다)
            lab.screen();
            lab.clock.advance(Duration.ofSeconds(1));
            assertEquals(0, lab.importZip(lab.root.version(v1).resolve("raw.zip")), lab.screen());
            String v3 = lab.current();
            VersionInfo i1 = VersionInfo.read(lab.root.version(v1).resolve(VersionInfo.NAME));
            VersionInfo i3 = VersionInfo.read(lab.root.version(v3).resolve(VersionInfo.NAME));
            assertEquals("202311~202610", i3.fields.get("창"));
            for (String n : com.zipinfo.data.replay.ReplayBuild.OUT_FILES) {
                assertEquals(i1.files.get(n), i3.files.get(n), n + "(11월 make와 같은 원문·같은 창이면 다섯 파일이 같다)");
            }
        }
    }
}
