package com.zipinfo.ai.data;

import java.util.Set;

/**
 * 법정동 이력 자리(실제 자료 층 1-②): 창(Window의 historyStart~historyEnd) 안에 시군구 코드 아래 있었던 법정동 경로.
 * 도구 trade_stats의 dong 검사와 ⓪(이름 낱낱)이 읽는다.
 * <ul>
 * <li>경로는 시군구 이름을 뺀 법정동 이름이다("가동", "봉담읍 와우리").</li>
 * <li>재생 구현은 History(얼린 codego_history_v1.csv)다.</li>
 * <li>구현은 읽기만 하고 여러 스레드에서 불러도 되어야 한다.</li>
 * </ul>
 */
public interface HistorySource {
    /** 창 안에 그 코드 아래 그 경로의 법정동이 있었는가. */
    boolean hasDong(String sgg5, String path);

    /** 창 안에서 그 아래에 리("읍면 리")가 있었던 읍·면 이름인가. */
    boolean hasRiUnder(String sgg5, String path);

    /** 창 안 법정동 경로의 이름 낱낱(…읍·…면·…동·…리). */
    Set<String> names();
}
