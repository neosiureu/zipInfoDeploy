package com.zipinfo.data.clean;

import com.zipinfo.data.Stop;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 도로명주소가 있어야 정해지는 거래(파이썬 picker cli.resolve_pending과 juso.find·exact). */
public final class Pendings {
    private final CodegoHistory h;
    private final JibunLookup juso;
    private final Cleaner cl;

    public Pendings(CodegoHistory h, JibunLookup juso, Cleaner cl) {
        this.h = h;
        this.juso = juso;
        this.cl = cl;
    }

    /** 정한 남김, 못 정하면 null. */
    public Cleaner.Kept resolve(Cleaner.Pending p) {
        Cleaner.Partial q = p.partial();
        String jt = Cleaner.jibunText(q.mtn(), q.bon(), q.bu());
        if (p.why().equals(Cleaner.WHY_SPLIT)) {
            String full = h.name(Cleaner.UPPER + "00000") + " " + Cleaner.NEUNG + " " + jt;
            List<Map<String, String>> hits = find(full, Cleaner.NEUNG + " " + jt, Set.copyOf(Cleaner.NEUNG_CODES), q);
            Set<String> got = new TreeSet<>(PyText.CODE_POINTS);
            for (Map<String, String> r : hits) {
                got.add(r.get("admCd"));
            }
            return got.size() == 1 ? cl.finish(p, got.iterator().next()) : null;
        }
        // 리 겹침: 같은 이름의 리마다 현재 전체 경로와 지번으로
        List<String> matched = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : p.riChoices().entrySet()) {
            for (String c : e.getValue()) {
                String full = h.name(c) + " " + jt;
                if (!find(full, h.path(c) + " " + jt, Set.of(c), q).isEmpty()) {
                    matched.add(c);
                }
            }
        }
        Set<String> uniq = new LinkedHashSet<>(matched);
        return uniq.size() == 1 ? cl.finish(p, matched.get(0)) : null;
    }

    /** 7절 찾는 순서: 검색어로 찾고, 정확히 맞는 결과가 없으면 '법정동 이름 + 지번'으로 한 번 더. */
    List<Map<String, String>> find(String fullQuery, String shortQuery, Set<String> admcds, Cleaner.Partial q) {
        List<Map<String, String>> hits = exact(juso.lookup(fullQuery), admcds, q);
        if (!hits.isEmpty()) {
            return hits;
        }
        return exact(juso.lookup(shortQuery), admcds, q);
    }

    /** 정확히 맞은 결과(admCd가 admcds 가운데 하나, 산 여부·본번·부번이 같음). bdMgtSn (길이, 글) 차례. */
    static List<Map<String, String>> exact(List<Map<String, String>> results, Set<String> admcds, Cleaner.Partial q) {
        List<Map<String, String>> hits = new ArrayList<>();
        for (Map<String, String> r : results) {
            if (admcds.contains(r.get("admCd")) && BigInteger.valueOf(q.mtn()).equals(digits(r.get("mtYn")))
                    && q.bon().equals(digits(r.get("lnbrMnnm"))) && q.bu().equals(digits(r.get("lnbrSlno")))) {
                hits.add(r);
            }
        }
        for (Map<String, String> r : hits) {
            if (PyText.readDigits(r.get("bdMgtSn")) == null) {
                throw new Stop("bdMgtSn이 숫자가 아니다");
            }
        }
        hits.sort(Comparator.comparingInt((Map<String, String> r) -> r.get("bdMgtSn").length())
                .thenComparing(r -> r.get("bdMgtSn"), PyText.CODE_POINTS));
        return hits;
    }

    /** 파이썬 juso._int: 앞뒤 빈칸을 지우고 숫자면 정수, 아니면 null. */
    static BigInteger digits(String s) {
        return PyText.readDigits(PyText.strip(s));
    }
}
