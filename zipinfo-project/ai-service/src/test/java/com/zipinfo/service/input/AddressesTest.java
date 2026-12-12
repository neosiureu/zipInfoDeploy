package com.zipinfo.service.input;

import static com.zipinfo.service.input.FakeSource.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.data.juso.JusoException;
import com.zipinfo.data.juso.LiveAddressException;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * 시험 A2(7-1 설계 g판 4.2·7절): 주소 풀기와 단지 ID.
 * <ul>
 * <li>예시 매물 75개를 여러 꼴로 넣어도 다시 만든 주소와 단지 ID가 얼린 stockAddress·complex_id와 75/75 같다.</li>
 * <li>도로명 꼴(그대로, 시도 줄임, 상세주소)의 답은 얼린 실제 도로명 검색 결과다.</li>
 * <li>지번 꼴의 답은 얼린 실제 지번 검색 결과(juso_jibun_v1.csv, picker가 그 땅의 지번 검색어로 받은 것)다.
 *     "실제 지번 검색어"는 그 검색어 글 그대로라 가정이 없다. 결과 행에서 만든 지번 꼴 둘(산 표기 둘)은 같은 땅의 지번 검색어라
 *     같은 결과를 받는다고 둔다. 실제 지번 결과는 도로명 결과보다 그 땅의 건물을 더 많이 준다(상대 검토, 7-1a 중간 판 a).</li>
 * <li>시군구 낱말을 뺀 묵은 꼴의 답은 그 매물의 도로명 검색 결과다(API가 같은 결과를 준다는 가정).</li>
 * <li>막힘 길과 다른 길은 가짜 결과로 본다. 가짜 값은 지어낸 이름과 코드다.</li>
 * </ul>
 * 주소와 지역 코드는 찍지 않는다. 실패 글에도 수만 넣는다.
 */
class AddressesTest {

    @Test
    void frozenListingsInManyForms() throws Exception {
        List<Map<String, String>> rows = Frozen.listings();
        AddressBook book = Frozen.book();
        Map<String, List<Map<String, String>>> jibunBook = Frozen.jibunBook();
        FakeSource src = new FakeSource(book);
        Addresses addresses = new Addresses(src);
        Map<String, Integer> same = new LinkedHashMap<>();
        int twoRoads = 0;
        int twoRoadsJibun = 0;
        int jibunHasMore = 0;
        int jibunHoldsRoad = 0;
        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> r = rows.get(i);
            String[] p = r.get("stockAddress").split("\\^\\^\\^", -1);
            String zip = p[0];
            String q0 = AddressBook.clean(p[1]);
            List<Map<String, String>> res = book.lookup(q0);
            Map<String, String> exact = null;
            for (Map<String, String> x : res) {
                if (x.get("zipNo").equals(zip) && x.get("roadAddrPart1").equals(q0)) {
                    assertNull(exact, "꼭 맞는 도로명 결과가 둘");
                    exact = x;
                }
            }
            assertTrue(exact != null, "얼린 결과에 그 매물의 도로명 결과가 있다");
            twoRoads += sameParcel(res, exact).size() > 1 ? 1 : 0;
            String jibunQuery = r.get("juso_query");
            List<Map<String, String>> jres = jibunBook.get(jibunQuery);
            assertTrue(jres != null && !jres.isEmpty(), "얼린 지번 결과에 그 매물의 지번 검색어가 있다");
            Set<String> roadSet = sameParcel(res, exact);
            Set<String> jibunSet = sameParcel(jres, exact);
            twoRoadsJibun += jibunSet.size() > 1 ? 1 : 0;
            jibunHoldsRoad += jibunSet.containsAll(roadSet) ? 1 : 0;
            jibunHasMore += jibunSet.size() > roadSet.size() ? 1 : 0;

            String si = exact.get("siNm");
            String sgg = exact.get("sggNm");
            assertTrue(q0.startsWith(si + " " + sgg + " "), "도로명 주소가 시도·시군구로 시작한다");
            String rest = q0.substring((si + " " + sgg + " ").length());
            List<String> others = Sido.others(si);
            assertTrue(!others.isEmpty(), "시도 표에 있는 시도");
            String shortSi = others.get(i % others.size());

            Map<String, String> forms = new LinkedHashMap<>();
            forms.put("그대로", r.get("stockAddress"));
            forms.put("시도 줄임", zip + "^^^" + shortSi + " " + sgg + " " + rest + "^^^");
            forms.put("상세주소", r.get("stockAddress") + "101동 1001호");
            forms.put("실제 지번 검색어", zip + "^^^" + jibunQuery + "^^^");
            forms.put("지번(온 시도, 산 띄움)", zip + "^^^" + jibun(exact, si, "산 ") + "^^^");
            forms.put("지번(줄인 시도, 산 붙임)", zip + "^^^" + jibun(exact, shortSi, "산") + "^^^");
            forms.put("시군구 뺀 묵은 꼴", zip + "^^^" + si + "  " + rest + "^^^");
            src.put(jibunQuery, jres).put(jibun(exact, si, "산 "), jres)
                    .put(Sido.expand(AddressBook.clean(jibun(exact, shortSi, "산"))), jres).put(si + " " + rest, res);
            for (Map.Entry<String, String> f : forms.entrySet()) {
                Addresses.Resolved got = addresses.resolve(f.getValue(), r.get("stockForm"));
                boolean ok = got.address().equals(r.get("stockAddress")) && got.complexId().equals(r.get("complex_id"));
                same.merge(f.getKey(), ok ? 1 : 0, Integer::sum);
            }
        }
        System.out.println("A2 75개 꼴마다 주소·단지 ID 같음: " + same);
        System.out.println("A2 도로명주소가 둘 이상인 땅: 도로명 결과 " + twoRoads + ", 지번 결과 " + twoRoadsJibun
                + ". 지번 결과가 도로명 결과의 건물을 모두 품음 " + jibunHoldsRoad + ", 지번 결과에만 건물이 더 있음 " + jibunHasMore);
        for (Map.Entry<String, Integer> e : same.entrySet()) {
            assertEquals(75, e.getValue(), e.getKey() + " 꼴에서 같은 수");
        }
        assertEquals(3, twoRoads, "도로명 결과로 도로명주소가 둘 이상인 땅의 수(설계 g판 4.2)");
        assertEquals(10, twoRoadsJibun, "지번 결과로 도로명주소가 둘 이상인 땅의 수(상대 검토)");
        assertEquals(75, jibunHoldsRoad);
        assertEquals(7, jibunHasMore);
    }

    /** 결과 가운데 exact와 같은 땅(우편번호도 같음)인 결과의 도로명주소 모음. */
    static Set<String> sameParcel(List<Map<String, String>> res, Map<String, String> exact) {
        Set<String> out = new TreeSet<>();
        for (Map<String, String> x : res) {
            boolean same = true;
            for (String k : List.of("zipNo", "admCd", "emdNm", "liNm", "mtYn", "lnbrMnnm", "lnbrSlno")) {
                same &= x.get(k).equals(exact.get(k));
            }
            if (same) {
                out.add(x.get("roadAddrPart1"));
            }
        }
        return out;
    }

    /** 결과 행에서 만든 지번 꼴: 시도 시군구 읍면동 [리] [산]본번[-부번]. */
    static String jibun(Map<String, String> x, String si, String mountain) {
        String li = x.get("liNm");
        String bu = x.get("lnbrSlno");
        return si + " " + x.get("sggNm") + " " + x.get("emdNm") + (li.isEmpty() ? "" : " " + li) + " "
                + (x.get("mtYn").equals("1") ? mountain : "") + x.get("lnbrMnnm") + (bu.equals("0") ? "" : "-" + bu);
    }

    // ---- 가짜 결과로 보는 길(지어낸 이름과 코드) ----

    static final String ZIP = "99999";
    static final String ADM = "9999910100";
    static final String ADM2 = "9999920100";

    static Map<String, String> road(String part1, String adm, String bon, String bu, String sn) {
        return row(ZIP, part1, adm, "가나동", "", "0", bon, bu, sn);
    }

    @Test
    void zeroThenWithoutSido() throws Exception {
        FakeSource src = new FakeSource();
        src.put("가나시 다라구 마바로 12", List.of()).put("다라구 마바로 12",
                List.of(road("가나시 다라구 마바로 12", ADM, "7", "0", "1")));
        Addresses.Resolved got = new Addresses(src).resolve(ZIP + "^^^가나시 다라구 마바로 12^^^", "1");
        assertEquals(ZIP + "^^^가나시 다라구 마바로 12^^^", got.address());
        assertEquals("apt|99999|가나동|0|7|0", got.complexId());
        assertEquals(List.of("가나시 다라구 마바로 12", "다라구 마바로 12"), src.asked);

        FakeSource none = new FakeSource();
        expect(new Addresses(none), ZIP + "^^^가나시 다라구 마바로 12^^^", Kind.ADDRESS_UNRESOLVED);
        assertEquals(List.of("가나시 다라구 마바로 12", "다라구 마바로 12"), none.asked, "0건이면 시도를 뗀 검색어로 한 번 더, 그뿐");

        FakeSource sido = new FakeSource();
        sido.put("서울특별시 다라구 마바로 12", List.of(road("서울특별시 다라구 마바로 12", ADM, "7", "0", "1")));
        assertEquals("rh|99999|가나동|0|7|0", new Addresses(sido).resolve(ZIP + "^^^서울 다라구 마바로 12^^^", "2").complexId());
        assertEquals(List.of("서울특별시 다라구 마바로 12"), sido.asked, "줄인 시도를 온 이름으로 바꿔 한 번에 찾는다");
    }

    @Test
    void parcelMustBeOne() throws Exception {
        FakeSource two = new FakeSource();
        two.put("가나시 마바로 12", List.of(road("가나시 마바로 12", ADM, "7", "0", "1"), road("가나시 마바로 12", ADM2, "7", "0", "2")));
        expect(new Addresses(two), ZIP + "^^^가나시 마바로 12^^^", Kind.ADDRESS_UNRESOLVED);

        FakeSource twoJibun = new FakeSource();
        twoJibun.put("가나시 가나동 7", List.of(road("가나시 마바로 12", ADM, "7", "0", "1"), road("가나시 마바로 30", ADM2, "7", "0", "2")));
        expect(new Addresses(twoJibun), ZIP + "^^^가나시 가나동 7^^^", Kind.ADDRESS_UNRESOLVED);

        FakeSource otherZip = new FakeSource();
        otherZip.put("가나시 마바로 12", List.of(row("88888", "가나시 마바로 12", ADM, "가나동", "", "0", "7", "0", "1")));
        expect(new Addresses(otherZip), ZIP + "^^^가나시 마바로 12^^^", Kind.ADDRESS_UNRESOLVED);

        FakeSource badRow = new FakeSource();
        badRow.put("가나시 마바로 12", List.of(road("가나시 마바로 12", "99999", "7", "0", "1")));
        expect(new Addresses(badRow), ZIP + "^^^가나시 마바로 12^^^", Kind.ADDRESS_UNRESOLVED);

        FakeSource unclean = new FakeSource();
        unclean.put("가나시 마바로 12", List.of(road("가나시  마바로 12", ADM, "7", "0", "1")));
        expect(new Addresses(unclean), ZIP + "^^^가나시 마바로 12^^^", Kind.ADDRESS_UNRESOLVED);

        // 다른 땅의 결과가 섞여 있어도 꼭 맞는 땅이 하나면 받는다
        FakeSource mixed = new FakeSource();
        mixed.put("가나시 마바로 12", List.of(road("가나시 마바로 120", ADM2, "9", "0", "1"), road("가나시 마바로 12", ADM, "7", "0", "2"),
                road("가나시 사아로 12", ADM2, "8", "0", "3")));
        assertEquals("apt|99999|가나동|0|7|0", new Addresses(mixed).resolve(ZIP + "^^^가나시 마바로 12^^^", "1").complexId());
    }

    @Test
    void undergroundTail() throws Exception {
        FakeSource src = new FakeSource();
        List<Map<String, String>> rows = List.of(road("가나시 마바로 지하 12", ADM, "7", "0", "1"));
        src.put("가나시 마바로 지하 12", rows).put("가나시 마바로 12", rows);
        Addresses a = new Addresses(src);
        assertEquals(ZIP + "^^^가나시 마바로 지하 12^^^", a.resolve(ZIP + "^^^가나시 마바로 지하 12^^^", "3").address());
        expect(a, ZIP + "^^^가나시 마바로 12^^^", Kind.ADDRESS_UNRESOLVED);
        assertEquals(new Addresses.RoadTail("마바로", true, 12, 0), Addresses.roadTail("가나시 마바로 지하 12".split(" ")));
        assertEquals(new Addresses.RoadTail("마바로", false, 12, 3), Addresses.roadTail("가나시 마바로 12-3".split(" ")));
        assertNull(Addresses.roadTail("지하 12".split(" ")));
    }

    @Test
    void jibunParcelWithTwoRoads() throws Exception {
        Map<String, String> a = road("가나시 마바로 14", ADM, "7", "1", "20");
        Map<String, String> b = road("가나시 마바로 12", ADM, "7", "1", "100");
        FakeSource src = new FakeSource();
        src.put("가나시 가나동 7-1", List.of(a, b)).put("가나시 마바로 12", List.of(a, b));
        Addresses addr = new Addresses(src);
        Addresses.Resolved j = addr.resolve(ZIP + "^^^가나시 가나동 7-1^^^", "1");
        assertEquals(ZIP + "^^^가나시 마바로 14^^^", j.address(), "지번이면 bdMgtSn이 가장 작은 결과(수로 비교: 20 < 100)");
        Addresses.Resolved r = addr.resolve(ZIP + "^^^가나시 마바로 12^^^", "1");
        assertEquals(ZIP + "^^^가나시 마바로 12^^^", r.address(), "도로명이면 도로명 꼬리로 맞은 결과");
        assertEquals(j.complexId(), r.complexId(), "단지 ID는 땅으로 정해져 같다");
    }

    @Test
    void mountainAndRi() throws Exception {
        Map<String, String> m = row(ZIP, "가나군 다라읍 마바로 3", ADM, "다라읍", "사아리", "1", "7", "0", "1");
        FakeSource src = new FakeSource();
        for (String q : List.of("가나군 다라읍 사아리 산 7", "가나군 다라읍 사아리 산7", "가나군 다라읍 사아리 7", "가나군 다라읍 7")) {
            src.put(q, List.of(m));
        }
        Addresses a = new Addresses(src);
        assertEquals("offi|99999|다라읍 사아리|1|7|0", a.resolve(ZIP + "^^^가나군 다라읍 사아리 산 7^^^", "3").complexId());
        assertEquals("offi|99999|다라읍 사아리|1|7|0", a.resolve(ZIP + "^^^가나군 다라읍 사아리 산7^^^", "3").complexId());
        expect(a, ZIP + "^^^가나군 다라읍 사아리 7^^^", Kind.ADDRESS_UNRESOLVED);
        expect(a, ZIP + "^^^가나군 다라읍 7^^^", Kind.ADDRESS_UNRESOLVED);
    }

    @Test
    void addressCallFailure() {
        FakeSource plain = new FakeSource();
        plain.failure = () -> new LiveAddressException("부르기 실패");
        Refusal r = refusal(new Addresses(plain), ZIP + "^^^가나시 마바로 12^^^");
        assertEquals(Kind.RETRY_LATER, r.kind());
        assertEquals(Refusal.Cause.ADDRESS_CALL, r.cause());
        assertFalse(r.jusoKey());

        FakeSource key = new FakeSource();
        key.failure = () -> new LiveAddressException("키", new JusoException("키 갈래", true));
        Refusal k = refusal(new Addresses(key), ZIP + "^^^가나시 마바로 12^^^");
        assertEquals(Kind.RETRY_LATER, k.kind());
        assertTrue(k.jusoKey());
        assertEquals(1, key.asked.size(), "부르기 실패면 시도를 뗀 다시 찾기를 하지 않는다");
    }

    @Test
    void sidoTable() {
        assertEquals("경기도 가나시 마바로 1", Sido.expand("경기 가나시 마바로 1"));
        assertEquals("전남광주통합특별시 가나구 마바로 1", Sido.expand("광주 가나구 마바로 1"));
        assertEquals("전남광주통합특별시 가나구 마바로 1", Sido.expand("광주광역시 가나구 마바로 1"));
        assertEquals("전남광주통합특별시 가나군 마바로 1", Sido.expand("전라남도 가나군 마바로 1"));
        assertEquals("광주시 가나읍 마바로 1", Sido.expand("광주시 가나읍 마바로 1"), "경기도 광주시와 헷갈리는 말은 바꾸지 않는다");
        assertEquals("서울특별시 가나구 마바로 1", Sido.expand("서울특별시 가나구 마바로 1"));
        assertEquals("강원특별자치도", Sido.expand("강원도"));
        assertEquals("가나시 마바로 1", Sido.expand("가나시 마바로 1"));
    }

    static void expect(Addresses a, String raw, Kind want) {
        assertEquals(want, refusal(a, raw).kind());
    }

    static Refusal refusal(Addresses a, String raw) {
        try {
            a.resolve(raw, "1");
        } catch (Refusal r) {
            return r;
        }
        fail("막혀야 하는데 지났다");
        return null;
    }
}
