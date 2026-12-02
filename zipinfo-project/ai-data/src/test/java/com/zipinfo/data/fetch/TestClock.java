package com.zipinfo.data.fetch;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** 시험용 시계: 손으로 돌린다. step을 주면 읽을 때마다 그만큼 간다(시간 상한 시험). */
public final class TestClock extends Clock {
    private volatile Instant now;
    private volatile Duration step = Duration.ZERO;

    public TestClock(Instant start) {
        this.now = start;
    }

    /** 2026-12-03 03:00:00 한국 시각. */
    public static TestClock kst3am() {
        return new TestClock(Instant.parse("2026-12-02T18:00:00Z"));
    }

    public synchronized void advance(Duration d) {
        now = now.plus(d);
    }

    public void step(Duration d) {
        step = d;
    }

    @Override
    public synchronized Instant instant() {
        Instant t = now;
        now = now.plus(step);
        return t;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        TestClock self = this;
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return zone;
            }

            @Override
            public Clock withZone(ZoneId z) {
                return self.withZone(z);
            }

            @Override
            public Instant instant() {
                return self.instant();
            }
        };
    }
}
