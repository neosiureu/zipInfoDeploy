package com.zipinfo.data.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.data.clean.PyCsv;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 엔진이 판을 쓰는 자리(3단계 설계 b판 2.3, 상대 b판 검토의 VersionStore). 진짜 이력 위의 시험 자료 a로 판을 만든다. */
class VersionStoreTest {
    @TempDir
    Path tmp;

    static long trades(TradeStore s, Path bundles) throws IOException {
        long n = 0;
        List<List<String>> rows = PyCsv.readAll(bundles);
        for (List<String> r : rows.subList(1, rows.size())) {
            n += s.trades(r.get(0), r.get(1), r.get(2)).size();
        }
        return n;
    }

    @Test
    void opensTheCurrentVersionAndSwitchesOnlyInTheBackground() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            assertEquals(0, lab.make());
            String v1 = lab.current();
            List<String> log = new CopyOnWriteArrayList<>();
            try (VersionStore store = VersionStore.open(lab.root.dir, Lab.REAL_HISTORY, AddressBook.empty(), log::add)) {
                VersionStore.Pinned p1 = store.pin();
                assertEquals(v1, p1.id());
                Path v = lab.root.version(v1);
                TradeStore direct = TradeStore.load(v.resolve("replay_trades_v1.csv"), v.resolve("replay_bundles_v1.csv"));
                TradeStore opened = (TradeStore) p1.data().trades();
                assertEquals(6 * 5 * 36, opened.bundleCount(), "API 여섯 × 코드 다섯 × 36달");
                assertEquals(direct.bundleCount(), opened.bundleCount());
                assertEquals(trades(direct, v.resolve("replay_bundles_v1.csv")), trades(opened, v.resolve("replay_bundles_v1.csv")));
                assertTrue(trades(opened, v.resolve("replay_bundles_v1.csv")) > 0);
                ValidityTable vt = ValidityTable.load(v.resolve("validity_v1.csv"));
                List<List<String>> rows = PyCsv.readAll(v.resolve("validity_v1.csv"));
                for (List<String> r : rows.subList(1, rows.size())) {
                    assertEquals(vt.judge(r.get(0), r.get(1), r.get(2), r.get(3)),
                            p1.data().validity().judge(r.get(0), r.get(1), r.get(2), r.get(3)));
                }
                // 새 판: 바탕에서 한 번 열고, 그동안은 옛 판을 준다
                lab.nextDay();
                assertEquals(0, lab.make());
                String v2 = lab.current();
                // 여는 동안(바탕 열기를 문에서 세워 둠)에도 pin()은 막히지 않고 옛 판을 준다(질문 안에서 열지 않는다)
                CountDownLatch gate = new CountDownLatch(1);
                store.beforeLoad = () -> {
                    try {
                        gate.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                };
                VersionStore.Pinned during = assertTimeoutPreemptively(Duration.ofSeconds(5), store::pin);
                assertEquals(v1, during.id());
                assertEquals(v1, assertTimeoutPreemptively(Duration.ofSeconds(5), store::pin).id(), "여는 중에 다시 불러도 한 번만 연다");
                gate.countDown();
                assertTrue(store.awaitIdle(30_000));
                store.beforeLoad = () -> { };
                VersionStore.Pinned p2 = store.pin();
                assertEquals(v2, p2.id());
                assertEquals(v1, p1.id(), "돌던 질문이 잡은 것은 그대로다");
                assertSame(p2, store.pin(), "바뀌지 않았으면 다시 열지 않는다");
                // 해시가 다른 판은 열지 않고 옛 판을 계속 준다. 같은 판을 다시 열려 하지 않는다
                lab.nextDay();
                assertEquals(0, lab.make());
                String v3 = lab.current();
                // 꼴은 맞고 값만 다른 파일(읽기는 되고 해시만 다르다): 첫 줄의 건수를 하나 늘린다
                Path vf = lab.root.version(v3).resolve("validity_v1.csv");
                List<List<String>> vr = PyCsv.readAll(vf);
                List<String> first = new java.util.ArrayList<>(vr.get(1));
                first.set(4, String.valueOf(Integer.parseInt(first.get(4)) + 1));
                StringBuilder sb = new StringBuilder(PyCsv.line(vr.get(0))).append(PyCsv.line(first));
                for (List<String> r : vr.subList(2, vr.size())) {
                    sb.append(PyCsv.line(r));
                }
                Files.writeString(vf, sb.toString(), StandardCharsets.UTF_8);
                ValidityTable.load(vf);
                store.pin();
                assertTrue(store.awaitIdle(30_000));
                assertEquals(v2, store.pin().id());
                assertTrue(store.awaitIdle(30_000));
                long refused = log.stream().filter(l -> l.equals("판 " + v3 + "을 열지 않았다(" + v2
                        + "을 계속 준다): validity_v1.csv의 SHA-256이 version.txt와 다르다")).count();
                assertEquals(1, refused, String.join("\n", log));
            }
        }
    }

    @Test
    void openRefusesAWrongHistoryOrNoCurrent() throws Exception {
        try (Lab lab = new Lab(tmp, Lab.FIXTURE.resolve("a"), Lab.REAL_HISTORY)) {
            IOException none = assertThrows(IOException.class,
                    () -> VersionStore.open(lab.root.dir, Lab.REAL_HISTORY, AddressBook.empty(), s -> { }));
            assertEquals("지금 판(current)이 없다", none.getMessage());
            assertEquals(0, lab.make());
            Path otherHistory = Lab.FIXTURE.resolve("b").resolve("history.csv");
            IOException e = assertThrows(IOException.class,
                    () -> VersionStore.open(lab.root.dir, otherHistory, AddressBook.empty(), s -> { }));
            assertTrue(e.getMessage().contains("SHA-256이 다르다"), e.getMessage());
        }
    }
}
