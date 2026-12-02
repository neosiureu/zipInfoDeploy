package com.zipinfo.ai.data;

import java.util.List;

/**
 * 거래 자리(실제 자료 층 1-②): (API, 시군구 코드, 달) 묶음마다 받은 건수와 다듬은 거래. 도구 trade_stats와 ②가 읽는다.
 * <ul>
 * <li>묶음 단위로만 묻는다. 모든 거래를 훑는 메서드는 두지 않는다. 그래서 구현은 묶음마다 필요할 때 읽어도 된다(3단계).</li>
 * <li>재생 구현은 TradeStore(얼린 재생 CSV)다.</li>
 * <li>여러 실행이 같은 자리를 함께 읽는다(하네스 동시 실행). 구현은 읽기만 하고 여러 스레드에서 불러도 되어야 한다.</li>
 * </ul>
 */
public interface TradeSource {
    /** 그 묶음을 받았으면 받은 건수(응답의 totalCount), 받지 않았으면 null. */
    Integer received(String api, String code, String ym);

    /** 그 묶음의 다듬은 거래(받은 차례). 받지 않았거나 남은 거래가 없으면 빈 목록. */
    List<Trade> trades(String api, String code, String ym);
}
