package com.zipinfo.service.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.ListingMeta;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Kind;
import com.zipinfo.service.PyJson;
import com.zipinfo.service.Refusal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 시험 A1(7-1 설계 g판 4.1·7절): 아홉 칸과 근거.
 * 예시 매물 75개의 CSV 글을 DB 꼴 글로 바꿔 넣으면, 나온 매물이 prep model_input(listings_input_v1.json)과 바이트까지 같아야 한다.
 * prep이 만든 파일의 해시는 experiment/prep/expected_v1.txt에 있다(파이썬으로 다시 만들어 같은 해시를 봤다).
 */
class InputTest {

    /** DB 꼴: 주소에 상세주소를 붙이고(홀수 줄), 매매·전세의 월세 칸은 null·빈 글·0을 돌려 넣는다. */
    static Map<String, String> dbForm(Map<String, String> csv, int i) {
        Map<String, String> m = new HashMap<>();
        for (String k : Listing.NINE) {
            m.put(k, csv.get(k));
        }
        if (i % 2 == 1) {
            m.put("stockAddress", csv.get("stockAddress") + "101동 1001호");
        }
        if (!csv.get("deal").equals("월세")) {
            m.put("stockFeeMonth", i % 3 == 0 ? null : i % 3 == 1 ? "" : "0");
        }
        return m;
    }

    @Test
    void sameBytesAsPrepModelInput() throws Exception {
        List<Map<String, String>> rows = Frozen.listings();
        assertEquals(75, rows.size());
        Intake intake = new Intake(Frozen.book());
        List<Object> items = new ArrayList<>();
        int metaSame = 0;
        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> csv = rows.get(i);
            String key = String.format("L%02d", i + 1);
            Intake.Prepared p = intake.prepare(dbForm(csv, i), area -> true);
            Listing l = p.listing(key);
            ListingMeta m = p.meta(key);
            if (m.complexId().equals(csv.get("complex_id")) && m.deal().equals(csv.get("deal"))
                    && m.layer().equals("-") && m.split().equals("service")) {
                metaSame++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", l.key());
            item.put("fields", l.fields());
            item.put("evidence", l.evidence());
            items.add(item);
        }
        assertEquals(75, metaSame, "단지 ID·거래가 얼린 매물과 같은 수");
        byte[] bytes = (PyJson.dumps(items) + "\n").getBytes(StandardCharsets.UTF_8);
        String got = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        assertEquals(Frozen.expectedPrep("listings_input_v1.json"), got, "prep model_input과 바이트가 같아야 한다");
        System.out.println("A1 75개: 단지 ID·거래 같음 " + metaSame + ", prep 매물 입력과 바이트 같음(" + bytes.length + "바이트)");
    }

    @Test
    void blockedBeforeAnyCall() throws Exception {
        List<Map<String, String>> rows = Frozen.listings();
        Map<String, String> rent = first(rows, "월세");
        Map<String, String> sale = first(rows, "매매");
        Map<String, String> jeonse = first(rows, "전세");
        FakeSource src = new FakeSource(Frozen.book());
        Intake intake = new Intake(src);

        // 월세 칸
        for (String fee : new String[] {null, "", "0", "1234", "123456789", "50", "0500000", "50000.5"}) {
            refused(intake, with(rent, "stockFeeMonth", fee), Kind.INPUT_SHAPE);
        }
        refused(intake, with(sale, "stockFeeMonth", "100000"), Kind.INPUT_SHAPE);
        refused(intake, with(jeonse, "stockFeeMonth", "1"), Kind.INPUT_SHAPE);
        // 면적·층
        for (String area : new String[] {"84.97", "84.0", "0", "-5", "", " 84", "08"}) {
            refused(intake, with(sale, "exclusiveArea", area), Kind.INPUT_SHAPE);
        }
        for (String floor : new String[] {"0", "-1", "B1", "", "1.5"}) {
            refused(intake, with(sale, "currentFloor", floor), Kind.INPUT_SHAPE);
        }
        // 가격 자릿수(만원 단위로 넣은 값 포함)
        for (String p : new String[] {"123456", "123456789012", "35000", "0", "1e8", " 350000000", "0350000000", ""}) {
            refused(intake, with(sale, "stockSellPrice", p), Kind.INPUT_SHAPE);
        }
        for (String p : new String[] {"1234567", "12345678901", "30000"}) {
            refused(intake, with(jeonse, "stockSellPrice", p), Kind.INPUT_SHAPE);
        }
        for (String p : new String[] {"12345", "12345678901", "1000"}) {
            refused(intake, with(rent, "stockSellPrice", p), Kind.INPUT_SHAPE);
        }
        // 날짜
        for (String d : new String[] {"2020/01/01", "2020-13-01", "2021-02-29", "20200101", "", "2020-1-01"}) {
            refused(intake, with(sale, "useApprovalDate", d), Kind.INPUT_SHAPE);
        }
        // 종류·거래·이름
        refused(intake, with(sale, "stockForm", "4"), Kind.OUT_OF_SCOPE);
        refused(intake, with(sale, "stockForm", "x"), Kind.INPUT_SHAPE);
        refused(intake, with(sale, "stockForm", null), Kind.INPUT_SHAPE);
        refused(intake, with(sale, "stockType", "3"), Kind.INPUT_SHAPE);
        refused(intake, with(sale, "stockType", ""), Kind.INPUT_SHAPE);
        refused(intake, with(sale, "stockName", ""), Kind.INPUT_SHAPE);
        refused(intake, with(sale, "stockName", "가<나>"), Kind.INPUT_SHAPE);
        // 주소 꼴(부르기 전)
        String zip = sale.get("stockAddress").split("\\^\\^\\^", -1)[0];
        for (String a : new String[] {zip + "^^^가나시 다라로 1", "1234^^^가나시 다라로 1^^^", zip + "^^^^^^", zip + "^^^  ^^^",
                zip + "^^^가나시 다라로 1^^^상세^^^더", zip + "^^^가나시 다라로^^^", zip + "^^^12^^^", "^^^가나시 다라로 1^^^", null}) {
            refused(intake, with(sale, "stockAddress", a), Kind.INPUT_SHAPE);
        }
        assertEquals(0, src.asked.size(), "꼴로 막힌 매물은 주소 원천을 부르지 않는다");

        // 범위 밖: 주소를 푼 뒤에 막는다
        refused(intake, sale, Kind.OUT_OF_SCOPE, area -> false);
        assertTrue(src.asked.size() > 0);
        System.out.println("A1 막힘 길: 모두 기대한 갈래, 꼴로 막힌 것은 주소 원천을 부르지 않음");
    }

    @Test
    void boundariesPass() throws Exception {
        List<Map<String, String>> rows = Frozen.listings();
        Map<String, String> rent = first(rows, "월세");
        Map<String, String> sale = first(rows, "매매");
        Map<String, String> jeonse = first(rows, "전세");
        Intake intake = new Intake(Frozen.book());
        for (String p : new String[] {"1000000", "10000000000"}) {
            assertEquals(p, intake.prepare(with(sale, "stockSellPrice", p), a -> true).fields().get("stockSellPrice"));
        }
        for (String p : new String[] {"10000000", "1000000000"}) {
            assertEquals(p, intake.prepare(with(jeonse, "stockSellPrice", p), a -> true).fields().get("stockSellPrice"));
        }
        for (String p : new String[] {"100000", "1000000000"}) {
            assertEquals(p, intake.prepare(with(rent, "stockSellPrice", p), a -> true).fields().get("stockSellPrice"));
        }
        for (String f : new String[] {"10000", "10000000"}) {
            Intake.Prepared p = intake.prepare(with(rent, "stockFeeMonth", f), a -> true);
            assertEquals(f, p.fields().get("stockFeeMonth"));
            assertEquals(Long.parseLong(f), p.evidence().get("매물.월세"));
        }
        Intake.Prepared leap = intake.prepare(with(sale, "useApprovalDate", "2020-02-29"), a -> true);
        assertEquals("2020-02-29", leap.fields().get("useApprovalDate"));
        Intake.Prepared spaced = intake.prepare(with(sale, "stockName", "  " + sale.get("stockName") + " "), a -> true);
        assertTrue(sale.get("stockName").equals(spaced.name()), "앞뒤 빈칸을 뗀 이름(이름은 찍지 않는다)");
        Intake.Prepared noFee = intake.prepare(with(sale, "stockFeeMonth", null), a -> true);
        assertEquals("0", noFee.fields().get("stockFeeMonth"));
        assertEquals(0L, noFee.evidence().get("매물.월세"));
        assertEquals(List.copyOf(noFee.fields().keySet()), Listing.NINE);
        assertEquals(List.copyOf(noFee.evidence().keySet()), Listing.EVIDENCE);
    }

    static Map<String, String> first(List<Map<String, String>> rows, String deal) {
        for (Map<String, String> r : rows) {
            if (r.get("deal").equals(deal)) {
                Map<String, String> m = new HashMap<>();
                for (String k : Listing.NINE) {
                    m.put(k, r.get(k));
                }
                return m;
            }
        }
        throw new IllegalStateException("그 거래의 매물이 없다");
    }

    static Map<String, String> with(Map<String, String> base, String key, String value) {
        Map<String, String> m = new HashMap<>(base);
        m.put(key, value);
        return m;
    }

    static void refused(Intake intake, Map<String, String> in, Kind want) {
        refused(intake, in, want, area -> true);
    }

    static void refused(Intake intake, Map<String, String> in, Kind want, java.util.function.Predicate<String> scope) {
        try {
            intake.prepare(in, scope);
            fail("막혀야 하는데 지났다");
        } catch (Refusal r) {
            assertEquals(want, r.kind(), "갈래(까닭: " + r.reason() + ")");
        }
    }
}
