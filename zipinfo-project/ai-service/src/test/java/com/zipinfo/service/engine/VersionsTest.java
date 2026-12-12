package com.zipinfo.service.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.data.Alerts;
import com.zipinfo.data.version.VersionStore;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 시험 B2의 판 쪽(7-1 설계 g판 4.7): 판 없음과 10분 뒤 다시 열기, K05와 다른 판(켜질 때는 막힘, 바뀔 때는 옛 판과 알림 한 줄). */
class VersionsTest {
    @TempDir
    Path tmp;

    static final class MovingClock extends Clock {
        Instant now = Instant.parse("2026-12-12T00:00:00Z");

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

    DataSet data(int prov, String name) throws IOException {
        return MiniData.data(tmp.resolve(name), null, new Window("202312", "202611", prov));
    }

    static Versions.Store store(AtomicReference<VersionStore.Pinned> current) {
        return new Versions.Store() {
            @Override
            public VersionStore.Pinned pin() {
                return current.get();
            }

            @Override
            public void close() {}
        };
    }

    @Test
    void noVersionReopensEveryTenMinutes() throws Exception {
        MovingClock clock = new MovingClock();
        AtomicInteger tries = new AtomicInteger();
        AtomicReference<VersionStore.Pinned> cur = new AtomicReference<>();
        Versions v = new Versions(() -> {
            tries.incrementAndGet();
            if (cur.get() == null) {
                throw new IOException("지금 판(current)이 없다");
            }
            return store(cur);
        }, 3, clock, tmp.resolve("root"), s -> { });
        assertEquals(1, tries.get());
        assertNull(v.startupProblem());
        assertTrue(v.pin().isEmpty());
        assertEquals(1, tries.get(), "10분 안에는 다시 열지 않는다");
        cur.set(new VersionStore.Pinned("v20261201-000000", data(3, "a")));
        clock.now = clock.now.plus(Duration.ofMinutes(9));
        assertTrue(v.pin().isEmpty());
        clock.now = clock.now.plus(Duration.ofMinutes(1));
        assertEquals("v20261201-000000", v.pin().orElseThrow().id());
        assertEquals(2, tries.get());
    }

    @Test
    void k05MismatchAtStartupBlocks() throws Exception {
        AtomicReference<VersionStore.Pinned> cur = new AtomicReference<>(new VersionStore.Pinned("v20261201-000000", data(2, "a")));
        Versions v = new Versions(() -> store(cur), 3, new MovingClock(), tmp.resolve("root"), s -> { });
        assertTrue(v.startupProblem() != null && v.startupProblem().contains("다르다"));
        assertTrue(v.pin().isEmpty());
    }

    @Test
    void k05MismatchOnChangeKeepsOldAndAlertsOnce() throws Exception {
        Path root = tmp.resolve("root");
        AtomicReference<VersionStore.Pinned> cur = new AtomicReference<>(new VersionStore.Pinned("v20261201-000000", data(3, "a")));
        List<String> log = new ArrayList<>();
        Versions v = new Versions(() -> store(cur), 3, new MovingClock(), root, log::add);
        assertNull(v.startupProblem());
        cur.set(new VersionStore.Pinned("v20261208-000000", data(2, "b")));
        assertEquals("v20261201-000000", v.pin().orElseThrow().id(), "옛 판을 계속 쓴다");
        assertEquals("v20261201-000000", v.pin().orElseThrow().id());
        List<List<String>> alerts = Alerts.read(root);
        assertEquals(1, alerts.size(), "그 판마다 알림 한 줄");
        assertEquals(List.of("service", "K05"), alerts.get(0).subList(1, 3));
        cur.set(new VersionStore.Pinned("v20261215-000000", data(3, "c")));
        assertEquals("v20261215-000000", v.pin().orElseThrow().id(), "맞는 새 판은 쓴다");
        assertEquals(1, Alerts.read(root).size());
    }
}
