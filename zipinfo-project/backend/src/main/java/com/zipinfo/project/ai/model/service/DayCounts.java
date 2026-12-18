package com.zipinfo.project.ai.model.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 회원 하루 횟수(7-1d 설계 b판 6절). 메모리에 한국 날짜로 센다. 다시 켜면 0부터다(돈은 일꾼의 하루 상한이 지킨다).
 * <ul>
 * <li>잡기와 돌려놓기는 {@link ConcurrentHashMap#compute} 하나로 한다. 그래서 회원마다 한 줄로 서고, 같은 회원이 동시에 눌러도 상한을 넘지 않는다.</li>
 * <li>잡은 날이 바뀐 뒤의 돌려놓기는 새 날의 수를 건드리지 않는다.</li>
 * </ul>
 */
public final class DayCounts {
    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** 잡은 칸: 누구의 어느 날 칸인가. */
    public record Slot(int memberNo, LocalDate day) {
    }

    private record Day(LocalDate day, int count) {
    }

    private final ConcurrentHashMap<Integer, Day> days = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int limit;

    public DayCounts(Clock clock, int limit) {
        this.clock = clock;
        this.limit = limit;
    }

    public int limit() {
        return limit;
    }

    /** 오늘 칸을 하나 잡는다. 상한이면 빈 값. */
    public Optional<Slot> reserve(int memberNo) {
        LocalDate today = LocalDate.now(clock.withZone(KST));
        Slot[] got = {null};
        days.compute(memberNo, (k, cur) -> {
            Day d = cur == null || !cur.day().equals(today) ? new Day(today, 0) : cur;
            if (d.count() >= limit) {
                return d;
            }
            got[0] = new Slot(memberNo, today);
            return new Day(today, d.count() + 1);
        });
        return Optional.ofNullable(got[0]);
    }

    /** 잡은 칸을 돌려놓는다. 그 날이 아직 그 회원의 날이고 수가 1 이상일 때만 내린다. */
    public void release(Slot slot) {
        days.computeIfPresent(slot.memberNo(), (k, cur) -> cur.day().equals(slot.day()) && cur.count() > 0 ? new Day(cur.day(), cur.count() - 1) : cur);
    }

    /** 오늘 쓴 수(시험과 로그). */
    public int today(int memberNo) {
        LocalDate today = LocalDate.now(clock.withZone(KST));
        Day d = days.get(memberNo);
        return d != null && d.day().equals(today) ? d.count() : 0;
    }
}
