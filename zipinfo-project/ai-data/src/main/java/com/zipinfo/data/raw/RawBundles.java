package com.zipinfo.data.raw;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * 국토부 원문의 묶음(API, 시군구 코드, 계약 달). 다듬기는 이 자리로만 원문을 읽는다.
 * 재생 구현은 {@link SnapshotZip}이고, 3단계의 부르기가 같은 자리를 구현한다.
 */
public interface RawBundles {
    /** 한 쪽: 쪽 번호와 거래 항목들(칸 이름 → 받은 글, 앞뒤 빈칸 그대로). */
    record Page(BigInteger number, List<Map<String, String>> items) {}

    /** 묶음의 쪽 수(읽지 않고 센다). */
    int pageCount(String api, String code, String ym);

    /** 묶음의 쪽들을 번호 차례로. 받은 쪽이 없으면 빈 목록이다. 쪽은 꺼낼 때 푼다. */
    Iterable<Page> pages(String api, String code, String ym);
}
