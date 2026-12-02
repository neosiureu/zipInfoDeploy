package com.zipinfo.data.clean;

import com.zipinfo.ai.data.Window;
import com.zipinfo.data.Stop;
import java.io.IOException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * code.go.kr 법정동 이력 표(codego_history_v1.csv)를 파이썬 picker codego.History와 똑같이 읽는다(설계 b판 2.2).
 * ai-core의 {@code History}는 도구가 쓰는 간추림이라 그대로 두고, 다듬기에 드는 것(경로, 잇기, 현재 코드, 앞 코드, 후보)을 모두 옮겼다.
 *
 * <p>법정동 경로: 이름에서 그 시군구 행(앞 5자리 + 00000)의 이름을 뗀 나머지.
 * 뒤 코드 y는 옛 코드 x에 대해 셋을 모두 채운다. (가) y의 생성일이 x의 폐지일과 같은 날이거나 다음 날이다.
 * (나) y의 경로가 x의 경로이거나 x의 경로에 이름 바꾸기를 건 것이다. (다) 두 코드의 시군구가 같거나, 두 시군구가
 * '짝이 하나뿐인 법정동'을 하나 이상 같이 가진다. 창은 창 값의 이력 창이다(재생 값 20231101~20261031).
 */
public final class CodegoHistory {
    /** 규칙 3.1이 적은 이름 바꾸기(옛 이름 → 현재 이름). */
    static final Map<String, String> RENAMES = Map.of("사곳리", "사곶리", "오산동", "여울동");

    public record Row(String code, String name, String created, String abolished, String status, String parent) {}

    private final String winStart;
    private final String winEnd;
    private final Map<String, Row> rows;
    private final Map<String, String> path = new HashMap<>();
    private final List<String> sortedDongs;
    private final Map<String, List<String>> next = new LinkedHashMap<>();
    private final Map<String, List<String>> prev = new LinkedHashMap<>();
    private final Set<String> links = new HashSet<>();
    private final Map<String, List<String>> cand = new HashMap<>();
    private final Map<String, Boolean> upper = new HashMap<>();

    public CodegoHistory(List<Row> rowList, Window window) {
        this.winStart = window.historyStart();
        this.winEnd = window.historyEnd();
        this.rows = new LinkedHashMap<>();
        for (Row r : rowList) {
            rows.put(r.code(), r);
        }
        for (Row r : rows.values()) {
            String code = r.code();
            if (PyText.from(code, 5).equals("00000")) {
                continue;
            }
            Row sgg = rows.get(PyText.slice(code, 0, 5) + "00000");
            if (sgg == null || !r.name().startsWith(sgg.name() + " ")) {
                throw new Stop("이력: 시군구 행이 없거나 이름이 시군구 이름으로 시작하지 않는 법정동이 있다");
            }
            path.put(code, r.name().substring(sgg.name().length() + 1));
        }
        List<String> codes = new ArrayList<>(path.keySet());
        codes.sort(PyText.CODE_POINTS);
        this.sortedDongs = List.copyOf(codes);
        buildLinks();
    }

    /** 파이썬 picker codego.load_history_rows와 같은 머리줄을 대 보고 읽는다. */
    public static CodegoHistory load(Path csv, Window window) throws IOException {
        List<List<String>> all = PyCsv.readAll(csv);
        if (all.isEmpty()) {
            throw new Stop("이력: 빈 csv");
        }
        if (!all.get(0).equals(com.zipinfo.ai.data.History.HEADER)) {
            throw new Stop("이력 표 머리가 다르다");
        }
        List<Row> rows = new ArrayList<>();
        for (List<String> r : all.subList(1, all.size())) {
            if (r.size() != 7) {
                throw new Stop("이력: 칸 수가 다른 줄이 있다(자바가 더 엄격한 곳)");
            }
            rows.add(new Row(r.get(0), r.get(1), r.get(2), r.get(3), r.get(4), r.get(5)));
        }
        return new CodegoHistory(rows, window);
    }

    // ------------------------------------------------------------------ 기본

    public boolean has(String code) {
        return rows.containsKey(code);
    }

    /** 이력 표의 이름(시군구 이름 포함). 없는 코드면 멈춘다(파이썬 KeyError). */
    public String name(String code) {
        Row r = rows.get(code);
        if (r == null) {
            throw new Stop("이력에 없는 코드를 찾았다");
        }
        return r.name();
    }

    public boolean inWindow(String code) {
        Row r = rows.get(code);
        return (r.created().isEmpty() || PyText.compareCodePoints(r.created(), winEnd) <= 0)
                && (r.abolished().isEmpty() || PyText.compareCodePoints(r.abolished(), winStart) > 0);
    }

    /** 법정동 경로. 시군구 행이나 없는 코드면 멈춘다(파이썬 KeyError). */
    public String path(String code) {
        String p = path.get(code);
        if (p == null) {
            throw new Stop("이력에 경로가 없는 코드를 찾았다");
        }
        return p;
    }

    public boolean isCurrent(String code) {
        return rows.get(code).status().equals("현존");
    }

    /** 법정동 행(시군구 행 빼고) 가운데 창 안에 있던 것. sgg5가 null이면 모두. 코드 차례. */
    public List<String> dongCodes(String sgg5) {
        List<String> out = new ArrayList<>();
        for (String c : sortedDongs) {
            if ((sgg5 == null || PyText.slice(c, 0, 5).equals(sgg5)) && inWindow(c)) {
                out.add(c);
            }
        }
        return out;
    }

    /** 폐지되지 않은 상위 코드: 시군구 행은 현존인데 그 아래 현존 법정동 행이 없다. */
    public boolean sggUpperOnly(String sgg5) {
        return upper.computeIfAbsent(sgg5, k -> {
            Row r = rows.get(k + "00000");
            if (r == null || !r.abolished().isEmpty()) {
                return false;
            }
            for (String c : path.keySet()) {
                if (PyText.slice(c, 0, 5).equals(k) && isCurrent(c)) {
                    return false;
                }
            }
            return true;
        });
    }

    /** 경로의 낱말마다 이름 바꾸기를 건다(파이썬 rename_path: " " 나누기는 끝의 빈 조각을 남긴다). */
    public static String renamePath(String p) {
        String[] toks = PyText.split(p, " ");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < toks.length; i++) {
            if (i > 0) {
                b.append(' ');
            }
            b.append(RENAMES.getOrDefault(toks[i], toks[i]));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ 잇기

    /** 하루 뒤(YYYYMMDD). 파이썬 _next_day: 1~9999년이 아니면 멈춘다. 1000년 앞은 자바가 더 엄격하게 멈춘다. */
    static String nextDay(String d) {
        if (!d.matches("[0-9]{8}")) {
            throw new Stop("이력: 폐지일이 여덟 자리 숫자가 아니다(자바가 더 엄격한 곳)");
        }
        try {
            LocalDate x = LocalDate.of(Integer.parseInt(d.substring(0, 4)), Integer.parseInt(d.substring(4, 6)),
                    Integer.parseInt(d.substring(6))).plusDays(1);
            if (x.getYear() < 1000 || x.getYear() > 9999) {
                throw new Stop("이력: 폐지일의 해가 1000~9999 밖이다");
            }
            return String.format("%04d%02d%02d", x.getYear(), x.getMonthValue(), x.getDayOfMonth());
        } catch (DateTimeException e) {
            throw new Stop("이력: 폐지일이 날짜가 아니다");
        }
    }

    private void buildLinks() {
        List<String> news = dongCodes(null);
        List<String> olds = new ArrayList<>();
        for (String c : news) {
            if (!rows.get(c).abolished().isEmpty()) {
                olds.add(c);
            }
        }
        Map<String, List<String>> cands = new LinkedHashMap<>();
        Map<String, List<String>> inv = new HashMap<>();
        for (String x : olds) {
            String ab = rows.get(x).abolished();
            Set<String> days = new HashSet<>(List.of(ab, nextDay(ab)));
            Set<String> want = new HashSet<>(List.of(path.get(x), renamePath(path.get(x))));
            List<String> ys = new ArrayList<>();
            for (String y : news) {
                if (!y.equals(x) && days.contains(rows.get(y).created()) && want.contains(path.get(y))) {
                    ys.add(y);
                }
            }
            cands.put(x, ys);
            for (String y : ys) {
                inv.computeIfAbsent(y, k -> new ArrayList<>()).add(x);
            }
        }
        for (Map.Entry<String, List<String>> e : cands.entrySet()) {
            String x = e.getKey();
            List<String> ys = e.getValue();
            if (ys.size() == 1 && inv.get(ys.get(0)).size() == 1
                    && !PyText.slice(x, 0, 5).equals(PyText.slice(ys.get(0), 0, 5))) {
                links.add(PyText.slice(x, 0, 5) + "|" + PyText.slice(ys.get(0), 0, 5));
            }
        }
        for (Map.Entry<String, List<String>> e : cands.entrySet()) {
            String x = e.getKey();
            List<String> keep = new ArrayList<>();
            for (String y : e.getValue()) {
                String xs = PyText.slice(x, 0, 5);
                String ysg = PyText.slice(y, 0, 5);
                if (ysg.equals(xs) || links.contains(xs + "|" + ysg)) {
                    keep.add(y);
                }
            }
            next.put(x, keep);
        }
        for (Map.Entry<String, List<String>> e : next.entrySet()) {
            for (String y : e.getValue()) {
                prev.computeIfAbsent(y, k -> new ArrayList<>()).add(e.getKey());
            }
        }
    }

    /** 잇기(옛 시군구 → 새 시군구, "xxxxx|yyyyy")의 코드 차례 목록. */
    public List<String> links() {
        List<String> out = new ArrayList<>(links);
        out.sort(PyText.CODE_POINTS);
        return out;
    }

    public List<String> nextCodes(String code) {
        return List.copyOf(next.getOrDefault(code, List.of()));
    }

    /** 그 법정동의 현재 10자리 코드들(둘로 갈라지면 둘). 이어지지 않으면 빈 목록. 코드 차례. */
    public List<String> currentOf(String code) {
        Set<String> out = new TreeSet<>(PyText.CODE_POINTS);
        Deque<String> stack = new ArrayDeque<>(List.of(code));
        Set<String> seen = new HashSet<>();
        while (!stack.isEmpty()) {
            String c = stack.pop();
            if (!seen.add(c)) {
                continue;
            }
            Row r = rows.get(c);
            if (r == null) {
                throw new Stop("이력에 없는 코드를 찾았다");
            }
            if (r.status().equals("현존")) {
                out.add(c);
            }
            for (String y : next.getOrDefault(c, List.of())) {
                stack.push(y);
            }
        }
        return new ArrayList<>(out);
    }

    /** 그 법정동의 앞 코드 전부(자기 포함, 창 안에 있던 것만). 코드 차례. */
    public List<String> beforeCodes(String code) {
        Set<String> out = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>(List.of(code));
        while (!stack.isEmpty()) {
            String c = stack.pop();
            if (!out.add(c)) {
                continue;
            }
            for (String x : prev.getOrDefault(c, List.of())) {
                stack.push(x);
            }
        }
        List<String> res = new ArrayList<>();
        for (String c : out) {
            if (inWindow(c)) {
                res.add(c);
            }
        }
        res.sort(PyText.CODE_POINTS);
        return res;
    }

    /** 3.3 후보 코드: 영역(현재 시군구의 현재 법정동들)이 창 안에서 속했던 5자리 코드. 코드 차례. */
    public List<String> candidates(String sgg5) {
        return List.copyOf(cand.computeIfAbsent(sgg5, k -> {
            Set<String> out = new TreeSet<>(PyText.CODE_POINTS);
            out.add(k);
            for (String c : dongCodes(k)) {
                if (isCurrent(c)) {
                    for (String b : beforeCodes(c)) {
                        out.add(PyText.slice(b, 0, 5));
                    }
                }
            }
            return new ArrayList<>(out);
        }));
    }
}
