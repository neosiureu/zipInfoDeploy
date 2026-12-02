package com.zipinfo.data.replay;

import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.Cleaner;
import com.zipinfo.data.clean.CodegoHistory;
import com.zipinfo.data.clean.PyText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 유효성 표(파이썬 prep validity.build와 같다). 영역은 매물의 현재 시군구다.
 * (영역, API, 달)마다 후보 코드별로 영역 거래 건수를 세고 판정한다: single, true_zero, one.
 * 건이 있는 후보가 둘 이상인 달이 나오면 멈춘다(파이썬 MultiSource).
 */
public final class ValidityBuild {
    private final Map<String, Integer> counts = new HashMap<>();

    /** 남긴 거래 하나를 센다: (영역 = 단지ID의 시군구, API, 달, 응답 코드). */
    public void count(String area, String api, String ym, String resp) {
        counts.merge(area + "|" + api + "|" + ym + "|" + resp, 1, Integer::sum);
    }

    public List<List<Object>> rows(CodegoHistory hist, List<String> areas, List<String> months) {
        List<String> sorted = new ArrayList<>(areas);
        sorted.sort(PyText.CODE_POINTS);
        List<List<Object>> rows = new ArrayList<>();
        for (String area : sorted) {
            List<String> cands = hist.candidates(area);
            for (String api : PyText.codeSorted(Cleaner.APIS)) {
                for (String ym : months) {
                    Map<String, Integer> cnt = new HashMap<>();
                    List<String> has = new ArrayList<>();
                    for (String c : cands) {
                        int n = counts.getOrDefault(area + "|" + api + "|" + ym + "|" + c, 0);
                        cnt.put(c, n);
                        if (n > 0) {
                            has.add(c);
                        }
                    }
                    String kase;
                    if (cands.size() == 1) {
                        kase = "single";
                    } else if (has.isEmpty()) {
                        kase = "true_zero";
                    } else if (has.size() == 1) {
                        kase = "one";
                    } else {
                        throw new Stop("건이 있는 후보가 둘 이상인 달이 있다");
                    }
                    for (String c : cands) {
                        boolean valid = !kase.equals("one") || c.equals(has.get(0));
                        String presc = valid ? "" : has.get(0);
                        rows.add(List.of(area, api, ym, c, cnt.get(c), valid ? 1 : 0, presc, kase));
                    }
                }
            }
        }
        return rows;
    }
}
