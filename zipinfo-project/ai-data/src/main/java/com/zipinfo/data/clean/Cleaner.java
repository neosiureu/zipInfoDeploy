package com.zipinfo.data.clean;

import com.zipinfo.data.Stop;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 규칙 v1 3.1(거래 다듬기)과 3.2(단지ID)를 파이썬 picker clean.Cleaner와 똑같이 한다(설계 b판 2.2·2.3).
 * 거래 하나를 읽어 셋 가운데 하나를 낸다: 남김({@link Kept}), 도로명주소가 있어야 정해짐({@link Pending}), 뺌({@link Dropped}).
 * 읽는 차례: 금액 → 면적 → 계약일·층·건축년도 → 해제 → 지번 → landCd → 법정동.
 */
public final class Cleaner {
    public static final Map<String, String> KIND = Map.of("apt_trade", "apt", "apt_rent", "apt", "rh_trade", "rh",
            "rh_rent", "rh", "offi_trade", "offi", "offi_rent", "offi");
    public static final Set<String> TRADE_APIS = Set.of("apt_trade", "rh_trade", "offi_trade");
    public static final Map<String, String> NAME_FIELD = Map.of("apt", "aptNm", "rh", "mhouseNm", "offi", "offiNm");
    /** 파이썬 snapshot.APIS(받은 차례). 다듬기는 코드 값 차례로 돈다. */
    public static final List<String> APIS = List.of("apt_trade", "apt_rent", "rh_trade", "rh_rent", "offi_trade", "offi_rent");
    public static final String CANCEL = "해제(O)";
    /** 파이썬 Pending.why 글. 셈 파일에는 땅 이름을 넣지 않으려고 다른 이름으로 적는다(build.Summary). */
    public static final String WHY_RI = "리 겹침";
    public static final String WHY_SPLIT = "능동 구 정하기";
    static final String NEUNG = "능동";
    static final List<String> NEUNG_CODES = List.of("4159510300", "4159710100");
    static final String UPPER = "41590";

    private static final Pattern DEC = Pattern.compile("-?[0-9]+(?:\\.[0-9]+)?");
    private static final Pattern JIBUN = Pattern.compile("([0-9]+)(?:-([0-9]+))?");

    public sealed interface Result permits Kept, Pending, Dropped {}

    /** 다듬은 거래. floor·build는 없으면 null, amt는 (거래금액) 또는 (보증금, 월세). */
    public record Kept(String api, String kind, String deal, String resp, String ym, BigInteger page, String cur10,
                       String sgg, String path, int mtn, BigInteger bon, BigInteger bu, BigInteger floor,
                       BigInteger build, BigInteger y, BigInteger m, BigInteger d, List<BigInteger> amt, String name,
                       String rawUmd) implements Result {}

    /** 도로명주소로 정하기 전의 칸(파이썬 Pending.fields). */
    public record Partial(int mtn, BigInteger bon, BigInteger bu, BigInteger floor, BigInteger build, BigInteger y,
                          BigInteger m, BigInteger d, List<BigInteger> amt, String name, String rawUmd) {}

    /** why가 리 겹침이면 riChoices(경로 → 현재 코드, 경로 차례), 갈라진 동이면 splitChoices(현재 코드). */
    public record Pending(String why, String api, String resp, String ym, BigInteger page, Partial partial,
                          Map<String, List<String>> riChoices, List<String> splitChoices) implements Result {}

    public record Dropped(String reason) implements Result {}

    /** 해제 줄 하나(row) 또는 열쇠를 못 만든 까닭(skip). */
    public record CancelLine(List<Object> row, String skip) {}

    private final CodegoHistory h;
    private final Map<String, Index> idx = new HashMap<>();

    public Cleaner(CodegoHistory history) {
        this.h = history;
    }

    // ------------------------------------------------------------------ 읽기

    /** 칸 값마다 NFC로 맞추고 앞뒤 빈칸을 지운다. */
    public static Map<String, String> fields(Map<String, String> item) {
        Map<String, String> f = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : item.entrySet()) {
            f.put(e.getKey(), PyText.norm(e.getValue()));
        }
        return f;
    }

    static String get(Map<String, String> f, String k) {
        return f.getOrDefault(k, "");
    }

    /** 금액: 쉼표를 지우고 정수로 읽는다. 아니면 null. */
    public static BigInteger readAmount(String s) {
        return PyText.readInt(s.replace(",", ""));
    }

    /** 전용면적: 소수 글이고 0보다 큰가. */
    public static boolean readArea(String s) {
        return DEC.matcher(s).matches() && new BigDecimal(s).signum() > 0;
    }

    /** (산 여부, 본번, 부번) 또는 null. 앞의 '산'을 떼고 남은 글의 앞뒤 빈칸을 지운다. */
    public static Object[] readJibun(String s) {
        int mtn = 0;
        if (s.startsWith("산")) {
            mtn = 1;
            s = PyText.strip(s.substring(1));
        }
        Matcher m = JIBUN.matcher(s);
        if (!m.matches()) {
            return null;
        }
        return new Object[] {mtn, new BigInteger(m.group(1)), new BigInteger(m.group(2) == null ? "0" : m.group(2))};
    }

    /** 7절 지번의 꼴: 부번이 0이면 본번만, 아니면 본번-부번, 산이면 앞에 '산'. */
    public static String jibunText(int mtn, BigInteger bon, BigInteger bu) {
        String s = bu.signum() == 0 ? bon.toString() : bon + "-" + bu;
        return (mtn != 0 ? "산" : "") + s;
    }

    /** 3.2 단지ID: 종류|현재 시군구 코드|현재 법정동 이름|산 여부|본번|부번 */
    public static String cid(Kept r) {
        return r.kind() + "|" + r.sgg() + "|" + r.path() + "|" + r.mtn() + "|" + r.bon() + "|" + r.bu();
    }

    // ------------------------------------------------------------------ 법정동

    record Index(Map<String, Set<String>> full, Map<String, Map<String, Set<String>>> ri) {}

    /** 응답 코드 resp의 (전체 경로 → 현재 코드들, 리 이름 → (전체 경로 → 현재 코드들)). */
    Index index(String resp) {
        return idx.computeIfAbsent(resp, k -> {
            Map<String, Set<String>> full = new HashMap<>();
            Map<String, Map<String, Set<String>>> ri = new HashMap<>();
            for (String c : h.dongCodes(k)) {
                String p = CodegoHistory.renamePath(h.path(c));
                List<String> cur = h.currentOf(c);
                full.computeIfAbsent(p, x -> new TreeSet<>(PyText.CODE_POINTS)).addAll(cur);
                String[] toks = PyText.split(p, " ");
                if (toks.length == 2) {
                    ri.computeIfAbsent(toks[1], x -> new HashMap<>())
                            .computeIfAbsent(p, x -> new TreeSet<>(PyText.CODE_POINTS)).addAll(cur);
                }
            }
            return new Index(full, ri);
        });
    }

    /** (상태, 값). 상태: ok(현재 10자리 코드), split(현재 코드 둘 이상), ri(겹치는 리), 그 밖은 뺀 까닭. */
    record Resolved(String state, String cur10, List<String> split, Map<String, List<String>> ri) {}

    Resolved resolveName(String api, String resp, Map<String, String> f) {
        String umd = get(f, "umdNm");
        if (umd.isEmpty()) {
            return new Resolved("법정동 이름 빔", null, null, null);
        }
        Index ix = index(resp);
        String u = CodegoHistory.renamePath(umd);
        String[] toks = PyText.split(u, " ");
        if (toks.length == 1 && u.endsWith("리") && !ix.full().containsKey(u)) {
            // 읍면 없이 온 리
            if (api.equals("apt_trade")) {
                // 아파트 매매는 읍면동 코드로 정한다. 10자리는 거래의 sggCd + umdCd.
                String ucd = get(f, "umdCd");
                if (ucd.isEmpty()) {
                    return new Resolved("읍면 없는 리, umdCd 빔", null, null, null);
                }
                String code = get(f, "sggCd") + ucd;
                if (!h.has(code) || PyText.from(code, 5).equals("00000")) {
                    return new Resolved("읍면 없는 리, umdCd가 이력에 없음", null, null, null);
                }
                List<String> cur = h.currentOf(code);
                if (cur.size() != 1) {
                    return new Resolved("읍면 없는 리, umdCd의 현재 코드가 하나가 아님", null, null, null);
                }
                return new Resolved("ok", cur.get(0), null, null);
            }
            Map<String, Set<String>> hits = ix.ri().get(u);
            if (hits == null || hits.isEmpty()) {
                return new Resolved("법정동 이름 맞지 않음", null, null, null);
            }
            Set<String> curs = new TreeSet<>(PyText.CODE_POINTS);
            for (Set<String> cs : hits.values()) {
                curs.addAll(cs);
            }
            if (curs.size() == 1) {
                return new Resolved("ok", curs.iterator().next(), null, null);
            }
            Map<String, List<String>> choices = new TreeMap<>(PyText.CODE_POINTS);
            for (Map.Entry<String, Set<String>> e : hits.entrySet()) {
                choices.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
            return new Resolved("ri", null, null, choices);
        }
        Set<String> cur = ix.full().get(u);
        if (cur == null || cur.isEmpty()) {
            return new Resolved("법정동 이름 맞지 않음", null, null, null);
        }
        if (cur.size() == 1) {
            return new Resolved("ok", cur.iterator().next(), null, null);
        }
        return new Resolved("split", null, new ArrayList<>(cur), null);
    }

    // ------------------------------------------------------------------ 다듬기

    public Result clean(String api, String resp, String ym, BigInteger page, Map<String, String> item) {
        Map<String, String> f = fields(item);
        String kind = KIND.get(api);
        if (kind == null) {
            throw new Stop("모르는 API다");
        }
        boolean trade = TRADE_APIS.contains(api);
        List<BigInteger> amt;
        String deal;
        if (trade) {
            BigInteger a = readAmount(get(f, "dealAmount"));
            if (a == null) {
                return new Dropped("금액을 못 읽음");
            }
            amt = List.of(a);
            deal = "매매";
        } else {
            BigInteger dep = readAmount(get(f, "deposit"));
            BigInteger mon = readAmount(get(f, "monthlyRent"));
            if (dep == null || mon == null) {
                return new Dropped("금액을 못 읽음");
            }
            if (mon.signum() < 0) {
                return new Dropped("월세가 0보다 작음");
            }
            amt = List.of(dep, mon);
            deal = mon.signum() == 0 ? "전세" : "월세";
        }
        if (!readArea(get(f, "excluUseAr"))) {
            return new Dropped("면적을 못 읽거나 0 이하");
        }
        BigInteger y = PyText.readInt(get(f, "dealYear"));
        BigInteger m = PyText.readInt(get(f, "dealMonth"));
        BigInteger d = PyText.readInt(get(f, "dealDay"));
        if (y == null || m == null || d == null) {
            return new Dropped("계약일을 못 읽음");
        }
        BigInteger floor = PyText.readInt(get(f, "floor"));
        BigInteger build = PyText.readInt(get(f, "buildYear"));
        if (build != null && build.compareTo(BigInteger.valueOf(1900)) < 0) {
            build = null;
        }
        // 해제
        if (trade) {
            String ct = get(f, "cdealType");
            if (ct.equals("O")) {
                return new Dropped(CANCEL);
            }
            if (!ct.isEmpty()) {
                return new Dropped("해제 여부 값을 모름");
            }
        }
        // 지번
        Object[] j = readJibun(get(f, "jibun"));
        if (j == null) {
            return new Dropped("지번을 못 읽음");
        }
        int mtn = (int) j[0];
        BigInteger bon = (BigInteger) j[1];
        BigInteger bu = (BigInteger) j[2];
        if (api.equals("apt_trade")) {
            String lc = get(f, "landCd");
            if (lc.equals("1")) {
                mtn = 0;
            } else if (lc.equals("2")) {
                mtn = 1;
            } else if (!lc.isEmpty()) {
                return new Dropped("landCd 값을 모름");
            }
        }
        // 법정동
        String umd = get(f, "umdNm");
        String name = get(f, NAME_FIELD.get(kind));
        Resolved r = resolveName(api, resp, f);
        if (r.state().equals("ok")) {
            return new Kept(api, kind, deal, resp, ym, page, r.cur10(), PyText.slice(r.cur10(), 0, 5), h.path(r.cur10()),
                    mtn, bon, bu, floor, build, y, m, d, amt, name, umd);
        }
        Partial partial = new Partial(mtn, bon, bu, floor, build, y, m, d, amt, name, umd);
        if (r.state().equals("split")) {
            if (resp.equals(UPPER) && CodegoHistory.renamePath(umd).equals(NEUNG) && r.split().equals(NEUNG_CODES)) {
                return new Pending(WHY_SPLIT, api, resp, ym, page, partial, null, List.copyOf(r.split()));
            }
            return new Dropped("현재 코드가 둘 이상");
        }
        if (r.state().equals("ri")) {
            return new Pending(WHY_RI, api, resp, ym, page, partial, r.ri(), null);
        }
        return new Dropped(r.state());
    }

    /** Pending을 도로명주소로 정한 현재 코드로 남김을 만든다(파이썬 Cleaner.finish). */
    public Kept finish(Pending p, String cur10) {
        Partial q = p.partial();
        String deal = TRADE_APIS.contains(p.api()) ? "매매" : (q.amt().get(1).signum() == 0 ? "전세" : "월세");
        return new Kept(p.api(), KIND.get(p.api()), deal, p.resp(), p.ym(), p.page(), cur10, PyText.slice(cur10, 0, 5),
                h.path(cur10), q.mtn(), q.bon(), q.bu(), q.floor(), q.build(), q.y(), q.m(), q.d(), q.amt(), q.name(),
                q.rawUmd());
    }

    /** 재생 저장소 한 줄(파이썬 prep replay.trade_row). 계약 달이 받은 달과 다르면 멈춘다. pos는 쪽 안 차례(0부터). */
    public static List<Object> tradeRow(Kept r, Map<String, String> f, int pos) {
        if (!r.y().multiply(BigInteger.valueOf(100)).add(r.m()).equals(new BigInteger(r.ym()))) {
            throw new Stop("계약 달이 받은 달과 다른 거래가 있다");
        }
        Object amount = "";
        Object deposit = "";
        Object monthly = "";
        if (TRADE_APIS.contains(r.api())) {
            amount = r.amt().get(0);
        } else {
            deposit = r.amt().get(0);
            monthly = r.amt().get(1);
        }
        List<Object> row = new ArrayList<>();
        row.add(r.api());
        row.add(r.resp());
        row.add(r.ym());
        row.add(r.page());
        row.add(pos);
        row.add(r.d());
        row.add(r.deal());
        row.add(cid(r));
        row.add(r.cur10());
        row.add(r.path());
        row.add(jibunText(r.mtn(), r.bon(), r.bu()));
        row.add(r.name());
        row.add(get(f, "excluUseAr"));
        row.add(r.floor());
        row.add(r.build());
        row.add(amount);
        row.add(deposit);
        row.add(monthly);
        row.add(r.rawUmd());
        return row;
    }

    /** 해제 줄 파일의 칸 열다섯(설계 b판 2.4). */
    public static final List<String> CANCEL_HEADER = List.of("api", "resp", "ym", "day", "deal", "jibun", "name", "area",
            "floor", "build_year", "raw_umd", "amount", "deposit", "monthly_rent", "cdeal_day");

    /**
     * '해제(O)'로 빠진 줄 하나(파이썬 clean_ref build.cancel_row). 그 줄은 금액·면적·계약일·층·건축년도 읽기를 이미 지났다.
     * 지번과 landCd는 정상 줄과 같은 읽기다. 열쇠를 만든 줄만 계약 달을 보고, 다르면 멈춘다(prep build에는 없는 멈춤).
     */
    public static CancelLine cancel(String api, String resp, String ym, Map<String, String> item) {
        Map<String, String> f = fields(item);
        Object[] j = readJibun(get(f, "jibun"));
        if (j == null) {
            return new CancelLine(null, "지번을 못 읽음");
        }
        int mtn = (int) j[0];
        if (api.equals("apt_trade")) {
            String lc = get(f, "landCd");
            if (lc.equals("1")) {
                mtn = 0;
            } else if (lc.equals("2")) {
                mtn = 1;
            } else if (!lc.isEmpty()) {
                return new CancelLine(null, "landCd 값을 모름");
            }
        }
        BigInteger y = PyText.readInt(get(f, "dealYear"));
        BigInteger m = PyText.readInt(get(f, "dealMonth"));
        BigInteger d = PyText.readInt(get(f, "dealDay"));
        if (!y.multiply(BigInteger.valueOf(100)).add(m).equals(new BigInteger(ym))) {
            throw new Stop("해제 줄의 계약 달이 받은 달과 다르다");
        }
        BigInteger floor = PyText.readInt(get(f, "floor"));
        BigInteger build = PyText.readInt(get(f, "buildYear"));
        if (build != null && build.compareTo(BigInteger.valueOf(1900)) < 0) {
            build = null;
        }
        List<Object> row = new ArrayList<>();
        row.add(api);
        row.add(resp);
        row.add(ym);
        row.add(d);
        row.add("매매");
        row.add(jibunText(mtn, (BigInteger) j[1], (BigInteger) j[2]));
        row.add(get(f, NAME_FIELD.get(KIND.get(api))));
        row.add(get(f, "excluUseAr"));
        row.add(floor);
        row.add(build);
        row.add(get(f, "umdNm"));
        row.add(readAmount(get(f, "dealAmount")));
        row.add("");
        row.add("");
        row.add(get(f, "cdealDay"));
        return new CancelLine(row, null);
    }
}
