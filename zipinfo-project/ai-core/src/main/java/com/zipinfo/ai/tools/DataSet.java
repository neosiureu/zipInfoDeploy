package com.zipinfo.ai.tools;

import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.data.HistorySource;
import com.zipinfo.ai.data.TradeSource;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.data.Window;
import java.util.Objects;

/**
 * 도구가 읽는 자료 넷과 그 창 값. 한 번 읽어 모든 실행이 같이 쓴다(읽기만 한다).
 * 거래·이력·주소는 자리(인터페이스)이고 지금 구현은 재생이다(실제 자료 층 1-②). 유효성 표는 거래와 이력으로 만든 것이다.
 * 창 값은 날짜에 묶인 자리(받는 달, 잠정, 이력 창, 모델에 가는 두 글)가 모두 쓴다.
 */
public record DataSet(TradeSource trades, ValidityTable validity, HistorySource history, AddressSource addresses, Window window) {
    public DataSet {
        Objects.requireNonNull(trades, "trades");
        Objects.requireNonNull(validity, "validity");
        Objects.requireNonNull(history, "history");
        Objects.requireNonNull(addresses, "addresses");
        Objects.requireNonNull(window, "window");
    }
}
