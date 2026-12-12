package com.zipinfo.service.input;

import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.ListingMeta;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Prints;
import com.zipinfo.service.Refusal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 받은 매물 칸에서 엔진에 넘길 매물과 메타를 만든다(7-1 설계 g판 4.1~4.3).
 * <ol>
 * <li>{@link Fields}: 종류, 거래, 이름, 수, 날짜. 부르는 일이 없어 먼저 한다.</li>
 * <li>{@link Addresses}: 주소 풀기(주소 원천을 부를 수 있다)와 단지 ID</li>
 * <li>범위: 단지 ID의 시군구가 지금 판에 없으면 {@link Kind#OUT_OF_SCOPE}다. 판은 바뀌므로 부르는 쪽이 넘긴다.</li>
 * </ol>
 * 아홉 칸의 차례는 ai-core {@link Listing#NINE}이고, 주소 칸은 다시 만든 주소, 이름 칸은 다듬은 이름이다.
 */
public final class Intake {
    private final Addresses addresses;

    public Intake(AddressSource source) {
        this.addresses = new Addresses(source);
    }

    /** 엔진에 넘길 것. 키(실행 키)는 일을 만들 때 붙인다. 운영에서는 일 ID다(4.2의 8). */
    public record Prepared(Map<String, String> fields, Map<String, Long> evidence, String complexId, String deal) {
        public Listing listing(String key) {
            return new Listing(key, fields, evidence);
        }

        /** 층은 "-", 나눔은 "service"다. 엔진은 메타의 area·kind·api만 읽고, 셋 다 단지 ID와 거래에서 나온다. */
        public ListingMeta meta(String key) {
            return new ListingMeta(key, complexId, deal, "-", "service");
        }

        public String name() {
            return fields.get("stockName");
        }

        /** 글 없이: 거래, 종류, 단지 ID의 표지만. 아홉 칸과 근거는 넣지 않는다. 엔진의 Listing·ListingMeta(ai-core)는 글을 그대로 찍으니 로그에 넣지 않는다. */
        @Override
        public String toString() {
            return "Prepared[거래=" + deal + ", 종류=" + complexId.substring(0, complexId.indexOf('|')) + ", 단지=" + Prints.tag(complexId)
                    + "]";
        }
    }

    /**
     * @param in      백엔드가 넘긴 아홉 칸(값은 글, 월세 칸은 null일 수 있다)
     * @param inScope 시군구 코드가 지금 판에 있는가
     */
    public Prepared prepare(Map<String, String> in, Predicate<String> inScope) throws Refusal {
        Fields.Checked c = Fields.check(in);
        Addresses.Resolved a = addresses.resolve(c.rawAddress(), c.form());
        if (!inScope.test(a.area())) {
            throw Refusal.of(Kind.OUT_OF_SCOPE, "판에 없는 시군구");
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("stockName", c.name());
        f.put("stockAddress", a.address());
        f.put("stockForm", c.form());
        f.put("stockType", c.type());
        f.put("stockSellPrice", c.price());
        f.put("stockFeeMonth", c.fee());
        f.put("exclusiveArea", c.area());
        f.put("currentFloor", c.floor());
        f.put("useApprovalDate", c.date());
        if (!List.copyOf(f.keySet()).equals(Listing.NINE)) {
            throw new IllegalStateException("아홉 칸 이름이나 차례가 ai-core와 다르다");
        }
        return new Prepared(Collections.unmodifiableMap(f), Collections.unmodifiableMap(c.evidence()), a.complexId(), c.deal());
    }
}
