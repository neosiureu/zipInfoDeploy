package com.zipinfo.data;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 다듬기를 멈추는 까닭. 파이썬이 멈추는 곳(ReplayError, FrozenError, MultiSource, 쪽 꼴 오류)과
 * 자바가 더 엄격한 곳(설계 b판 2.3 10)에서 던진다. 멈추면 결과 폴더를 만들지 않는다.
 * 글에는 땅 이름·거래 값을 넣지 않는다(화면에 나온다).
 * <p>
 * 갈래(7-0 설계 d판 2·3절): make가 마지막 상태 줄(make_last.txt)과 멈춤 기록에 적는 이름이다. 갈래가 없는 멈춤은 null이고,
 * make에서는 STOP으로 적는다. MULTI_SOURCE 멈춤은 칸 목록을 싣는다(영역 코드·API·달·후보 코드·건수 줄, 지역 코드가 든다:
 * 화면에 내지 않는다).
 */
public final class Stop extends RuntimeException {
    public static final String MULTI_SOURCE = "MULTI_SOURCE";

    private final String kind;
    private final List<List<String>> cells;

    public Stop(String message) {
        this(null, message, List.of());
    }

    public Stop(String message, Throwable cause) {
        super(message, cause);
        this.kind = null;
        this.cells = List.of();
    }

    private Stop(String kind, String message, List<List<String>> cells) {
        super(message);
        this.kind = kind;
        this.cells = List.copyOf(cells);
    }

    /** 갈래를 실은 멈춤(DISK·LOCK 따위). */
    public static Stop of(String kind, String message) {
        return new Stop(kind, message, List.of());
    }

    /** 건이 있는 후보가 둘 이상인 칸들(줄마다 영역 코드·API·달·후보 코드·건수). */
    public static Stop multiSource(String message, List<List<String>> cells) {
        return new Stop(MULTI_SOURCE, message, cells);
    }

    /** 갈래(없으면 null). */
    public String kind() {
        return kind;
    }

    /** MULTI_SOURCE의 칸 줄(그 밖은 빈 목록). */
    public List<List<String>> cells() {
        return cells;
    }

    /** MULTI_SOURCE의 칸 수: (영역, API, 달)이 다른 것의 수. */
    public int cellCount() {
        Set<String> s = new LinkedHashSet<>();
        for (List<String> r : cells) {
            s.add(r.get(0) + "|" + r.get(1) + "|" + r.get(2));
        }
        return s.size();
    }
}
