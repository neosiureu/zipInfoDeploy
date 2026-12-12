package com.zipinfo.service.input;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.data.juso.LiveAddressException;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Prints;
import com.zipinfo.service.Refusal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 주소 풀기와 단지 ID(7-1 설계 g판 4.2). 사이트의 주소 글({@code 우편번호^^^주소^^^상세})에서 실험과 같은 도로명 꼴 주소와 단지 ID를 만든다.
 * <ol>
 * <li>나누기: {@code ^^^}로 세 칸, 우편번호 다섯 자리, 둘째 칸이 비지 않음. 상세주소(셋째 칸)는 버린다.
 *     둘째 칸이 건물번호·지번으로 끝나지 않으면 맞출 꼬리가 없으니 부르기 전에 {@link Kind#INPUT_SHAPE}다.</li>
 * <li>검색어: {@link AddressBook#clean}(도구와 같은 다듬기) 뒤 첫 낱말을 {@link Sido} 표로 바꾼다.</li>
 * <li>찾기: 주소 원천(운영은 LiveAddress). 0건이면 첫 낱말을 뗀 검색어로 한 번 더 찾는다. 부르기 실패는
 *     {@link Kind#RETRY_LATER}(ADDRESS_CALL)이고, 키 갈래면 {@link Refusal#jusoKey()}가 참이다.</li>
 * <li>꼭 맞는 결과: 우편번호가 같고,
 *     도로명 꼬리(끝에서 읽은 도로명, 지하 여부, 건물번호)가 같거나,
 *     지번 꼬리(읍면동, 리, 산, 본번, 부번. "산 12"와 "산12"를 둘 다 읽음)가 결과의 emdNm·liNm·mtYn·lnbrMnnm·lnbrSlno와 같은 결과</li>
 * <li>그 결과들이 가리키는 땅(admCd, emdNm, liNm, mtYn, 본번, 부번)이 하나일 때만 받는다. 아니면 {@link Kind#ADDRESS_UNRESOLVED}다.</li>
 * <li>주소로 쓸 결과: 도로명 꼬리로 맞은 결과가 있으면 그 가운데, 없으면(지번 매물) 맞은 결과 가운데 bdMgtSn이 가장 작은 것.
 *     지번 매물의 땅에 도로명주소가 둘 이상일 때의 규칙이다. 단지 ID는 땅으로 정해져 어느 결과든 같다.</li>
 * <li>다시 만든 주소: {@code 우편번호^^^roadAddrPart1^^^}. 단지 ID: {@code 종류|admCd 앞 다섯|emdNm(리가 있으면 "emdNm liNm")|mtYn|lnbrMnnm|lnbrSlno},
 *     종류는 stockForm 1 apt, 2 rh, 3 offi다.</li>
 * </ol>
 * 범위(판에 그 시군구가 있는가)는 {@link Intake}가 본다. 글(까닭)에는 주소와 지역 코드를 넣지 않는다.
 */
public final class Addresses {
    private static final String SEP = "^^^";
    private static final Pattern ZIP = Pattern.compile("[0-9]{5}");
    private static final Pattern NUMBER = Pattern.compile("([0-9]{1,9})(?:-([0-9]{1,9}))?");
    private static final Pattern LOT = Pattern.compile("[0-9]{1,9}");
    private static final Pattern ADM = Pattern.compile("[0-9]{10}");
    private static final Pattern SN = Pattern.compile("[0-9]{1,40}");
    private static final Map<String, String> KINDS = Map.of("1", "apt", "2", "rh", "3", "offi");
    private static final Comparator<Map<String, String>> BY_SN = Comparator
            .comparingInt((Map<String, String> r) -> r.get("bdMgtSn").length())
            .thenComparing(r -> r.get("bdMgtSn"));

    private final AddressSource source;

    public Addresses(AddressSource source) {
        this.source = Objects.requireNonNull(source);
    }

    /** 다시 만든 주소와 단지 ID. */
    public record Resolved(String address, String complexId) {
        /** 시군구 코드(단지 ID의 둘째 칸, ListingMeta.area와 같다). */
        public String area() {
            return complexId.split("\\|")[1];
        }

        /** 글 없이: 단지 ID의 표지만(단지 ID에도 지역 코드와 읍면동 이름이 든다). */
        @Override
        public String toString() {
            return "Resolved[단지=" + Prints.tag(complexId) + "]";
        }
    }

    /** 끝에서 읽은 도로명 꼬리. */
    record RoadTail(String road, boolean under, long main, long sub) {
        @Override
        public String toString() {
            return "RoadTail[도로=" + Prints.tag(road) + ", 지하=" + under + "]";
        }
    }

    /** 끝에서 읽은 지번 꼬리. at은 지번이 시작하는 낱말 자리("산"이 따로 있으면 그 자리)다. */
    record JibunTail(int at, boolean mountain, long main, long sub) {}

    public Resolved resolve(String raw, String form) throws Refusal {
        String kind = KINDS.get(form);
        if (kind == null) {
            throw new IllegalArgumentException("stockForm은 Fields가 먼저 지킨다");
        }
        String[] parts = (raw == null ? "" : raw).split(Pattern.quote(SEP), -1);
        if (parts.length != 3 || !ZIP.matcher(parts[0]).matches()) {
            throw shape("주소 세 칸 꼴");
        }
        String zip = parts[0];
        String body = AddressBook.clean(parts[1]);
        if (body.isEmpty()) {
            throw shape("주소 둘째 칸 빔");
        }
        String[] tokens = body.split(" ");
        RoadTail road = roadTail(tokens);
        JibunTail jibun = jibunTail(tokens);
        if (road == null && jibun == null) {
            throw shape("주소 꼬리 꼴");
        }

        String query = Sido.expand(body);
        List<Map<String, String>> rows = find(query);
        if (rows.isEmpty()) {
            int sp = query.indexOf(' ');
            if (sp > 0) {
                rows = find(query.substring(sp + 1));
            }
        }

        List<Map<String, String>> byRoad = new ArrayList<>();
        List<Map<String, String>> matched = new ArrayList<>();
        for (Map<String, String> r : rows) {
            if (!zip.equals(r.get("zipNo"))) {
                continue;
            }
            String part1 = r.get("roadAddrPart1");
            boolean roadHit = road != null && part1 != null && road.equals(roadTail(AddressBook.clean(part1).split(" ")));
            boolean jibunHit = jibun != null && jibunMatches(tokens, jibun, r);
            if (roadHit || jibunHit) {
                if (!usable(r)) {
                    throw unresolved("결과 칸 꼴");
                }
                matched.add(r);
                if (roadHit) {
                    byRoad.add(r);
                }
            }
        }
        Set<String> parcels = new LinkedHashSet<>();
        for (Map<String, String> r : matched) {
            parcels.add(parcel(r));
        }
        if (parcels.size() != 1) {
            throw unresolved(parcels.isEmpty() ? "꼭 맞는 땅 없음" : "꼭 맞는 땅 둘 이상");
        }
        Map<String, String> pick = (byRoad.isEmpty() ? matched : byRoad).stream().min(BY_SN).orElseThrow();

        String emd = pick.get("emdNm");
        String li = pick.get("liNm");
        String complexId = kind + "|" + pick.get("admCd").substring(0, 5) + "|" + (li.isEmpty() ? emd : emd + " " + li) + "|"
                + pick.get("mtYn") + "|" + pick.get("lnbrMnnm") + "|" + pick.get("lnbrSlno");
        return new Resolved(pick.get("zipNo") + SEP + pick.get("roadAddrPart1") + SEP, complexId);
    }

    private List<Map<String, String>> find(String query) throws Refusal {
        List<Map<String, String>> r;
        try {
            r = source.lookup(query);
        } catch (LiveAddressException e) {
            throw Refusal.retry(Refusal.Cause.ADDRESS_CALL, "주소 API 실패", e.key());
        }
        return r == null ? List.of() : r;
    }

    /** 끝 낱말이 건물번호(본번 또는 본번-부번)이고 그 앞이 도로명(또는 "지하" 앞이 도로명)이면 꼬리, 아니면 null. */
    static RoadTail roadTail(String[] t) {
        int n = t.length;
        if (n < 2) {
            return null;
        }
        long[] num = number(t[n - 1]);
        if (num == null) {
            return null;
        }
        if (t[n - 2].equals("지하")) {
            return n < 3 ? null : new RoadTail(t[n - 3], true, num[0], num[1]);
        }
        return new RoadTail(t[n - 2], false, num[0], num[1]);
    }

    /** 끝이 지번(본번 또는 본번-부번, 앞에 "산 " 또는 "산")이면 꼬리, 아니면 null. 읍면동·리는 결과와 댈 때 본다. */
    static JibunTail jibunTail(String[] t) {
        int n = t.length;
        if (n < 2) {
            return null;
        }
        String last = t[n - 1];
        boolean mountain = false;
        int at = n - 1;
        if (last.startsWith("산")) {
            mountain = true;
            last = last.substring(1);
        } else if (t[n - 2].equals("산")) {
            mountain = true;
            at = n - 2;
        }
        long[] num = number(last);
        return num == null ? null : new JibunTail(at, mountain, num[0], num[1]);
    }

    private static boolean jibunMatches(String[] t, JibunTail j, Map<String, String> r) {
        String mt = r.get("mtYn");
        if (!("1".equals(mt) && j.mountain() || "0".equals(mt) && !j.mountain())) {
            return false;
        }
        String bon = r.get("lnbrMnnm");
        String bu = r.get("lnbrSlno");
        if (bon == null || bu == null || !LOT.matcher(bon).matches() || !LOT.matcher(bu).matches()
                || Long.parseLong(bon) != j.main() || Long.parseLong(bu) != j.sub()) {
            return false;
        }
        String emd = r.get("emdNm");
        String li = r.get("liNm");
        if (emd == null || emd.isEmpty() || li == null) {
            return false;
        }
        if (li.isEmpty()) {
            return j.at() >= 1 && t[j.at() - 1].equals(emd);
        }
        return j.at() >= 2 && t[j.at() - 2].equals(emd) && t[j.at() - 1].equals(li);
    }

    /** "12" → {12, 0}, "12-3" → {12, 3}. 꼴이 다르면 null. */
    private static long[] number(String s) {
        Matcher m = NUMBER.matcher(s);
        if (!m.matches()) {
            return null;
        }
        return new long[] {Long.parseLong(m.group(1)), m.group(2) == null ? 0 : Long.parseLong(m.group(2))};
    }

    /** 주소와 단지 ID를 만들 수 있는 결과인가. roadAddrPart1은 다듬은 글과 같아야 한다(실험의 주소와 같은 꼴). */
    private static boolean usable(Map<String, String> r) {
        String part1 = r.get("roadAddrPart1");
        String adm = r.get("admCd");
        String emd = r.get("emdNm");
        String li = r.get("liNm");
        String mt = r.get("mtYn");
        String bon = r.get("lnbrMnnm");
        String bu = r.get("lnbrSlno");
        String sn = r.get("bdMgtSn");
        return part1 != null && !part1.isEmpty() && !part1.contains(SEP) && part1.equals(AddressBook.clean(part1))
                && adm != null && ADM.matcher(adm).matches()
                && emd != null && !emd.isEmpty() && li != null
                && ("0".equals(mt) || "1".equals(mt))
                && bon != null && LOT.matcher(bon).matches() && bu != null && LOT.matcher(bu).matches()
                && sn != null && SN.matcher(sn).matches();
    }

    private static String parcel(Map<String, String> r) {
        return r.get("admCd") + "|" + r.get("emdNm") + "|" + r.get("liNm") + "|" + r.get("mtYn") + "|"
                + Long.parseLong(r.get("lnbrMnnm")) + "|" + Long.parseLong(r.get("lnbrSlno"));
    }

    private static Refusal shape(String reason) {
        return Refusal.of(Kind.INPUT_SHAPE, reason);
    }

    private static Refusal unresolved(String reason) {
        return Refusal.of(Kind.ADDRESS_UNRESOLVED, reason);
    }
}
