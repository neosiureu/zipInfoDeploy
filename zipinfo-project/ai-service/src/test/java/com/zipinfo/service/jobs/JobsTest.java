package com.zipinfo.service.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.data.Alerts;
import com.zipinfo.data.version.VersionStore;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import com.zipinfo.service.engine.Engine;
import com.zipinfo.service.engine.MiniData;
import com.zipinfo.service.engine.OneRun;
import com.zipinfo.service.engine.Versions;
import com.zipinfo.service.input.Intake;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 시험 C1(7-1 설계 g판 4.6·7절): 일 줄·하루 돈·다시 쓰기. 실행은 가짜(Runner)이고, 매물·판은 지어낸 작은 판(MiniData)이다.
 * 동시 2, 줄 20, 줄과 도는 일 모두 묶음, 꺼낼 때 다시 봄, 다시 켜서 이어 셈, 열쇠, 끌 때 기다림, SUBMITTED만 담음, 겹친 요청, 무작위 일 ID,
 * 멈춤, 알림 줄.
 */
class JobsTest {
    static Engine engine;
    @TempDir
    Path tmp;
    Path root;
    MovingClock clock;
    DataSet data;
    AtomicReference<VersionStore.Pinned> current;
    List<String> log;
    FakeRunner runner;
    Jobs jobs;

    @BeforeAll
    static void load() throws Exception {
        engine = Engine.load(Frozen.EXP);
    }

    static final class MovingClock extends Clock {
        volatile Instant now = Instant.parse("2026-12-12T03:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** 가짜 실행: 일 ID마다 정한 결과를 낸다. hold가 서 있으면 풀릴 때까지 기다린다. */
    static final class FakeRunner implements Jobs.Runner {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger runningNow = new AtomicInteger();
        final AtomicInteger maxRunning = new AtomicInteger();
        final AtomicBoolean sawInterrupt = new AtomicBoolean();
        volatile CountDownLatch hold;
        volatile Function<OneRun.Job, OneRun.Result> result = j -> done("답 글", "0.003");
        final List<String> ids = Collections.synchronizedList(new ArrayList<>());

        @Override
        public OneRun.Result run(OneRun.Job job, com.zipinfo.service.engine.RunLog log) {
            calls.incrementAndGet();
            ids.add(job.id());
            int n = runningNow.incrementAndGet();
            maxRunning.accumulateAndGet(n, Math::max);
            try {
                CountDownLatch h = hold;
                if (h != null) {
                    h.await(10, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                sawInterrupt.set(true);
            } finally {
                runningNow.decrementAndGet();
            }
            return result.apply(job);
        }
    }

    static OneRun.Result done(String answer, String cost) {
        return new OneRun.Result(null, null, false, "SUBMITTED", answer, 3, new BigDecimal(cost), 0, null, null);
    }

    static OneRun.Result failed(Kind kind, Refusal.Cause cause, String outcome, String cost) {
        return new OneRun.Result(kind, cause, false, outcome, null, 2, new BigDecimal(cost), 0, null, null);
    }

    static Versions.Store store(AtomicReference<VersionStore.Pinned> cur) {
        return new Versions.Store() {
            @Override
            public VersionStore.Pinned pin() {
                return cur.get();
            }

            @Override
            public void close() {}
        };
    }

    @BeforeEach
    void setUp() throws Exception {
        root = tmp.resolve("root");
        clock = new MovingClock();
        data = MiniData.data(tmp.resolve("d"), null, new Window("202312", "202611", 3));
        current = new AtomicReference<>(new VersionStore.Pinned("v20261201-000000", data));
        log = Collections.synchronizedList(new ArrayList<>());
        runner = new FakeRunner();
        jobs = jobs(new BigDecimal("1.00"));
    }

    Jobs jobs(BigDecimal cap) throws Exception {
        Versions versions = new Versions(() -> store(current), 3, clock, root, log::add);
        return new Jobs(new Intake(data.addresses()), engine.questions(), versions, new Spend(root, clock, cap), runner, root, clock, log::add,
                "시험");
    }

    @AfterEach
    void tearDown() {
        if (runner.hold != null) {
            runner.hold.countDown();
        }
        jobs.close();
    }

    static Jobs.Request req(int i) {
        return new Jobs.Request(MiniData.dbForm(String.valueOf(350_000_000 + i * 1000)), "T1", null);
    }

    static String id(Jobs.Reply r) {
        return (String) r.body().get("job");
    }

    void awaitRunning(int n) throws Exception {
        for (int i = 0; i < 500 && runner.runningNow.get() < n; i++) {
            Thread.sleep(10);
        }
        assertEquals(n, runner.runningNow.get());
    }

    Map<String, Object> awaitEnd(String id) throws Exception {
        for (int i = 0; i < 500; i++) {
            Map<String, Object> b = jobs.get(id).body();
            String s = (String) b.get("status");
            if (!s.equals("queued") && !s.equals("running")) {
                return b;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("일이 끝나지 않았다");
    }

    @Test
    void twoRunAtOnceAndQueueOfTwenty() throws Exception {
        runner.hold = new CountDownLatch(1);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Jobs.Reply r = jobs.submit(req(i));
            assertEquals(202, r.status());
            assertEquals(true, r.body().get("new"));
            ids.add(id(r));
        }
        awaitRunning(2);
        for (int i = 2; i < 22; i++) {
            Jobs.Reply r = jobs.submit(req(i));
            assertEquals(202, r.status(), "줄 20까지");
            ids.add(id(r));
        }
        Jobs.Reply busy = jobs.submit(req(22));
        assertEquals(503, busy.status());
        assertEquals("busy", busy.body().get("status"));
        Map<String, Object> h = jobs.health().body();
        assertEquals(2, h.get("running"));
        assertEquals(20, h.get("queued"));
        runner.hold.countDown();
        for (String id : ids) {
            assertEquals("done", awaitEnd(id).get("status"));
        }
        assertEquals(22, runner.calls.get());
        assertEquals(2, runner.maxRunning.get(), "동시 2");
        for (String id : ids) {
            UUID.fromString(id);
        }
        assertEquals(22, ids.stream().distinct().count());
    }

    @Test
    void spendHoldsAndRechecksAtTake() throws Exception {
        jobs.close();
        jobs = jobs(new BigDecimal("0.05"));
        runner.hold = new CountDownLatch(1);
        runner.result = j -> done("답", "0.03");
        String a = id(jobs.submit(req(1)));
        String b = id(jobs.submit(req(2)));
        awaitRunning(2);
        String c = id(jobs.submit(req(3)));
        assertTrue(c != null, "묶음 0.015×3 = 0.045 ≤ 0.05");
        Jobs.Reply d = jobs.submit(req(4));
        assertEquals("refused", d.body().get("status"));
        assertEquals("LIMIT", d.body().get("kind"), "넷째는 0.06 > 0.05");
        runner.hold.countDown();
        assertEquals("done", awaitEnd(a).get("status"));
        assertEquals("done", awaitEnd(b).get("status"));
        Map<String, Object> cc = awaitEnd(c);
        assertEquals("refused", cc.get("status"), "앞 일들이 0.06을 써서 꺼낼 때 막힌다");
        assertEquals("LIMIT", cc.get("kind"));
        assertEquals(0, new BigDecimal("0.06").compareTo(new Spend(root, clock, new BigDecimal("0.05")).today()), "다시 열어도 이어 센다");
        clock.now = clock.now.plus(Duration.ofDays(1));
        assertEquals(0, BigDecimal.ZERO.compareTo(new Spend(root, clock, new BigDecimal("0.05")).today()), "한국 날짜가 바뀌면 0부터");
    }

    @Test
    void cacheOnlySubmittedAndVersionInKey() throws Exception {
        String a = id(jobs.submit(req(1)));
        assertEquals("done", awaitEnd(a).get("status"));
        Jobs.Reply again = jobs.submit(req(1));
        assertEquals(200, again.status());
        assertEquals("done", again.body().get("status"));
        assertEquals("답 글", again.body().get("answer"));
        assertNotEquals(a, id(again), "다시 쓰기도 새 일 ID");
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) again.body().get("costUsd")));
        assertEquals(1, runner.calls.get(), "다시 쓰기는 모델을 부르지 않는다");
        assertEquals("done", jobs.get(id(again)).body().get("status"));

        runner.result = j -> failed(Kind.NO_ANSWER, null, "FAILED_NO_SUBMIT", "0.002");
        String b = id(jobs.submit(req(2)));
        assertEquals("failed", awaitEnd(b).get("status"));
        Jobs.Reply b2 = jobs.submit(req(2));
        assertEquals(202, b2.status(), "NO_ANSWER는 담지 않는다");
        awaitEnd(id(b2));
        runner.result = j -> failed(Kind.RETRY_LATER, Refusal.Cause.TIME, "TIME", "0.012");
        String c = id(jobs.submit(req(3)));
        Map<String, Object> cb = awaitEnd(c);
        assertEquals("RETRY_LATER", cb.get("kind"));
        assertEquals("TIME", cb.get("cause"));
        assertEquals(202, jobs.submit(req(3)).status(), "RETRY_LATER는 담지 않는다");

        runner.result = j -> done("새 판 답", "0.003");
        current.set(new VersionStore.Pinned("v20261208-000000", data));
        Jobs.Reply newVersion = jobs.submit(req(1));
        assertEquals(202, newVersion.status(), "판 ID가 열쇠에 들어 판이 바뀌면 다시 돈다");
        Map<String, Object> nv = awaitEnd(id(newVersion));
        assertEquals("v20261208-000000", ((Map<?, ?>) nv.get("version")).get("id"));
        assertEquals("2026-12-08", ((Map<?, ?>) nv.get("version")).get("madeOn"));
        assertEquals("202611", ((Map<?, ?>) nv.get("version")).get("windowEnd"));
    }

    @Test
    void overlappingRequestsShareOneJob() throws Exception {
        runner.hold = new CountDownLatch(1);
        Jobs.Reply a = jobs.submit(req(1));
        Jobs.Reply b = jobs.submit(req(1));
        assertEquals(202, b.status());
        assertEquals(id(a), id(b));
        assertEquals(false, b.body().get("new"));
        runner.hold.countDown();
        awaitEnd(id(a));
        assertEquals(1, runner.calls.get(), "버튼을 두 번 눌러도 모델은 한 번");
    }

    @Test
    void refusalsBeforeQueue() throws Exception {
        Jobs.Request bad = new Jobs.Request(MiniData.dbForm("350000000"), "T4", null);
        assertEquals(400, jobs.submit(bad).status(), "매매에 T4는 400");
        Map<String, String> fee = MiniData.dbForm("350000000");
        fee.put("stockFeeMonth", "100000");
        assertEquals("INPUT_SHAPE", jobs.submit(new Jobs.Request(fee, "T1", null)).body().get("kind"));
        DataSet other = MiniData.data(tmp.resolve("o"), null, new Window("202312", "202611", 3));
        Files.writeString(tmp.resolve("o").resolve("validity.csv"), String.join(",", com.zipinfo.ai.data.ValidityTable.HEADER) + "\n"
                + "99990,apt_trade,202610,99990,0,1,,true_zero\n");
        DataSet narrow = new DataSet(other.trades(), com.zipinfo.ai.data.ValidityTable.load(tmp.resolve("o").resolve("validity.csv")),
                other.history(), other.addresses(), other.window());
        current.set(new VersionStore.Pinned("v20261202-000000", narrow));
        assertEquals("OUT_OF_SCOPE", jobs.submit(req(1)).body().get("kind"), "판에 없는 시군구");
        Jobs none = new Jobs(new Intake(data.addresses()), engine.questions(), new Versions(() -> {
            throw new java.io.IOException("지금 판이 없다");
        }, 3, clock, root, log::add), new Spend(root, clock, new BigDecimal("1")), runner, root, clock, log::add, "시험");
        try {
            assertEquals("NO_VERSION", none.submit(req(1)).body().get("kind"));
            assertEquals(false, none.health().body().get("ready"));
            assertNull(none.health().body().get("version"));
        } finally {
            none.close();
        }
        assertEquals(0, runner.calls.get());
    }

    @Test
    void pausedStopsQueueAndNewJobs() throws Exception {
        runner.hold = new CountDownLatch(1);
        String a = id(jobs.submit(req(1)));
        String b = id(jobs.submit(req(2)));
        awaitRunning(2);
        String c = id(jobs.submit(req(3)));
        runner.result = j -> {
            if (j.id().equals(a)) {
                return new OneRun.Result(Kind.PAUSED, null, false, "RESUME_LATER", null, 1, new BigDecimal("0.001"), 0,
                        new OneRun.PauseInfo("RESUME_LATER", 429, "rate_limit_error", "enforced_spend_limit_reached"), null);
            }
            // b는 a의 멈춤이 처리된 뒤에 끝난다(b의 일꾼이 c를 먼저 꺼내 돌리지 않게).
            for (int i = 0; i < 500 && !"failed".equals(jobs.get(a).body().get("status")); i++) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return done("답", "0.003");
        };
        runner.hold.countDown();
        assertEquals("PAUSED", awaitEnd(a).get("kind"));
        Map<String, Object> cc = awaitEnd(c);
        assertEquals("refused", cc.get("status"));
        assertEquals("PAUSED", cc.get("kind"), "줄에 있던 일도 PAUSED");
        awaitEnd(b);
        assertEquals("PAUSED", jobs.submit(req(4)).body().get("kind"), "멈춘 뒤 새 일을 받지 않는다");
        assertEquals("RESUME_LATER", jobs.health().body().get("paused"));
        List<List<String>> alerts = Alerts.read(root);
        assertEquals(1, alerts.stream().filter(l -> l.get(2).equals("PAUSED")).count());
    }

    @Test
    void noAnswerOutcomesAlertOnce() throws Exception {
        runner.result = j -> new OneRun.Result(Kind.NO_ANSWER, null, false, "EXCEPTION", null, 1, BigDecimal.ZERO, 0, null,
                "java.lang.IllegalStateException");
        awaitEnd(id(jobs.submit(req(1))));
        awaitEnd(id(jobs.submit(req(2))));
        runner.result = j -> failed(Kind.NO_ANSWER, null, "STOP_OTHER_STOP_REASON", "0.001");
        awaitEnd(id(jobs.submit(req(3))));
        List<List<String>> alerts = Alerts.read(root);
        List<List<String>> na = alerts.stream().filter(l -> l.get(2).equals("NO_ANSWER")).toList();
        assertEquals(2, na.size(), "끝 꼴·예외 클래스마다 처음 한 번");
        assertTrue(na.get(0).get(3).contains("EXCEPTION java.lang.IllegalStateException"));
        assertFalse(String.join("|", alerts.stream().map(l -> String.join(",", l)).toList()).contains("가단지"), "알림 줄에 매물 글이 없다");
    }

    @Test
    void slowAddressAnswersInTimeAndFinishesBehind() throws Exception {
        CountDownLatch slow = new CountDownLatch(1);
        AtomicInteger behind = new AtomicInteger();
        AddressSource real = data.addresses();
        AddressSource src = q -> {
            try {
                slow.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            behind.incrementAndGet();
            return real.lookup(q);
        };
        jobs.close();
        Versions versions = new Versions(() -> store(current), 3, clock, root, log::add);
        jobs = new Jobs(new Intake(src), engine.questions(), versions, new Spend(root, clock, BigDecimal.ONE), runner, root, clock, log::add, "시험");
        jobs.intakeWait(Duration.ofMillis(150));
        for (int i = 1; i <= Jobs.INTAKE_THREADS; i++) {
            long t0 = System.nanoTime();
            Jobs.Reply r = jobs.submit(req(i));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertEquals("refused", r.body().get("status"));
            assertEquals("RETRY_LATER", r.body().get("kind"));
            assertEquals("ADDRESS_CALL", r.body().get("cause"));
            assertTrue(ms >= 120 && ms < 2000, "기다림만큼 기다린 뒤 답한다: " + ms);
        }
        long t0 = System.nanoTime();
        Jobs.Reply full = jobs.submit(req(99));
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 200, "뒤에서 도는 받기가 다 차면 기다리지 않는다");
        assertEquals("RETRY_LATER", full.body().get("kind"));
        assertEquals(0, runner.calls.get(), "답한 뒤에 일이 만들어지지 않는다");
        slow.countDown();
        Jobs.Reply ok = null;
        for (int i = 0; i < 100 && (ok == null || ok.status() != 202); i++) {
            ok = jobs.submit(req(1));
            if (ok.status() != 202) {
                Thread.sleep(20);
            }
        }
        assertEquals(202, ok.status(), "뒤의 찾기가 끝나면 받는다");
        assertTrue(behind.get() >= Jobs.INTAKE_THREADS, "기다림을 넘긴 찾기도 뒤에서 끝까지 돌았다");
        System.out.println("C1 느린 주소: 기다림(시험 0.15초)에 RETRY_LATER(ADDRESS_CALL), 받기 " + Jobs.INTAKE_THREADS
                + "개가 차면 바로 거절, 찾기는 뒤에서 끝남");
    }

    /** 상대 검토의 각본: 판 없음으로 켠 뒤 10분이 지나 받기가 판을 그 자리에서 여는데 오래 걸린다. */
    @Test
    void lateVersionOpenMakesNoJob() throws Exception {
        AtomicInteger opens = new AtomicInteger();
        Versions late = new Versions(() -> {
            if (opens.incrementAndGet() == 1) {
                throw new java.io.IOException("지금 판이 없다");
            }
            try {
                Thread.sleep(600);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return store(current);
        }, 3, clock, root, log::add);
        jobs.close();
        jobs = new Jobs(new Intake(data.addresses()), engine.questions(), late, new Spend(root, clock, BigDecimal.ONE), runner, root, clock, log::add,
                "시험");
        jobs.acceptLimit(Duration.ofMillis(400));
        assertEquals("NO_VERSION", jobs.submit(req(1)).body().get("kind"));
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        long t0 = System.nanoTime();
        Jobs.Reply r = jobs.submit(req(1));
        assertTrue((System.nanoTime() - t0) / 1_000_000 >= 550, "판을 여는 동안 기다렸다");
        assertEquals(200, r.status());
        assertEquals("refused", r.body().get("status"));
        assertEquals("RETRY_LATER", r.body().get("kind"));
        assertEquals("TIME", r.body().get("cause"));
        Jobs.Reply ok = jobs.submit(req(1));
        assertEquals(202, ok.status(), "판이 열린 뒤의 받기는 일을 만든다");
        assertEquals(true, ok.body().get("new"));
        assertEquals("done", awaitEnd(id(ok)).get("status"));
        assertEquals(1, runner.calls.get(), "늦은 받기로는 일이 돌지 않았다");
        assertEquals(2, opens.get());
        System.out.println("C1 4.5초 지킴(시험 0.4초): 판을 0.6초 동안 연 받기는 RETRY_LATER(TIME)이고 일을 만들지 않음, 다음 받기는 202");
    }

    /** 매물 받기가 끝난 뒤 자물쇠를 기다리느라 늦어도 일을 만들지 않는다(새 일 바로 앞의 지킴). */
    @Test
    void lateLockMakesNoJob() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AddressSource real = data.addresses();
        AddressSource src = q -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return real.lookup(q);
        };
        jobs.close();
        Versions versions = new Versions(() -> store(current), 3, clock, root, log::add);
        jobs = new Jobs(new Intake(src), engine.questions(), versions, new Spend(root, clock, BigDecimal.ONE), runner, root, clock, log::add, "시험");
        jobs.acceptLimit(Duration.ofMillis(400));
        AtomicReference<Jobs.Reply> got = new AtomicReference<>();
        Thread t = new Thread(() -> got.set(jobs.submit(req(1))));
        t.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        synchronized (jobs) {
            release.countDown();
            Thread.sleep(600);
        }
        t.join(5000);
        assertEquals("RETRY_LATER", got.get().body().get("kind"));
        assertEquals("TIME", got.get().body().get("cause"));
        assertEquals(0, runner.calls.get());
        assertNull(jobs.health().body().get("paused"));
        assertEquals(0, jobs.health().body().get("queued"), "줄에 든 일이 없다");
        System.out.println("C1 4.5초 지킴: 매물 받기 뒤 자물쇠에서 늦어도 일을 만들지 않음");
    }

    @Test
    void shutdownWaitsWithoutInterrupt() throws Exception {
        runner.hold = new CountDownLatch(1);
        String a = id(jobs.submit(req(1)));
        awaitRunning(1);
        Thread release = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            runner.hold.countDown();
        });
        release.start();
        long t0 = System.nanoTime();
        jobs.close();
        assertTrue((System.nanoTime() - t0) / 1_000_000 >= 250, "돌고 있는 일을 기다린다");
        assertFalse(runner.sawInterrupt.get(), "일 스레드를 끊지 않는다");
        assertEquals("done", jobs.get(a).body().get("status"));
        assertEquals(503, jobs.submit(req(2)).status(), "끄는 중에는 받지 않는다");
    }
}
