package com.zipinfo.data.diff;

import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.Cleaner;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * f판 4단계 가르기(4-2 설계 a판 2절): 두 판의 재생 줄을 같음 → 해제 → 정정 → 늦은 신고 → 그 밖으로 가른다. 읽기만 한다.
 * <ul>
 * <li>열쇠는 열한 칸, 값은 셋이다. 다듬은 칸 셋은 열쇠에서 빼고, 같음으로 짝지은 두 줄에서 따로 댄다.</li>
 * <li>수는 줄 수로만 정한다. 어느 줄을 짝지을지는 '그 밖' 갈래를 위해 원문 짝을 먼저 고른다(2.2.1). 수는 바뀌지 않는다.</li>
 * <li>묶음(api, resp, ym)마다 한다. 열쇠에 묶음이 들어 있다.</li>
 * <li>화면에는 수, API, 달, 칸 이름만 낸다. 값과 코드가 든 줄은 plan4.tsv(판 밖)로만 간다.</li>
 * </ul>
 */
final class Plan4 {
    /** Cleaner가 읽는 원문 칸(재생 줄의 열쇠·값·다듬은 칸과 빼기 판정을 정한다). cdealDay는 해제 줄에만 쓴다. */
    static final Set<String> ROW_TAGS = Set.of("dealAmount", "deposit", "monthlyRent", "excluUseAr", "dealYear", "dealMonth",
            "dealDay", "floor", "buildYear", "cdealType", "jibun", "landCd", "umdNm", "umdCd", "sggCd", "aptNm", "mhouseNm",
            "offiNm");
    static final List<String> RENT_APIS = List.of("apt_rent", "rh_rent", "offi_rent");

    static final int NONE = -1;
    static final int SAME = 0;
    static final int CANCEL = 1;
    static final int FIX = 2;
    static final int LATE = 3;
    static final int OTHER = 4;

    /** 달·API마다 세는 칸. */
    static final int OLD = 0;
    static final int NEW = 1;
    static final int SAME_N = 2;
    static final int C_AFTER = 3;
    static final int C_30 = 4;
    static final int C_EARLY = 5;
    static final int C_UNKNOWN = 6;
    static final int FIX_N = 7;
    static final int LATE_N = 8;
    static final int OTHER_OLD = 9;
    static final int OTHER_NEW = 10;
    static final int DERIVED = 11;
    static final int WIDTH = 12;

    /** 그 밖 갈래 칸: 옛 (가)(나)(다)(라), 새 (가)(나)(다)(라). */
    static final String[] BRANCH = {"가", "나", "다", "라"};

    private static final int[] KEY = {0, 1, 2, 5, 6, 10, 11, 12, 13, 14, 18};
    private static final int[] VALUE = {15, 16, 17};
    private static final int[] DERIVED_COLS = {7, 8, 9};
    private static final Pattern CDAY = Pattern.compile("(\\d{2})\\.(\\d{1,2})\\.(\\d{1,2})");
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

    private Plan4() {}

    // ------------------------------------------------------------------ 줄과 가르기 핵심

    /** 줄 하나: 열쇠, 값, 다듬은 칸(각각 \u0001로 이은 글), 계약일(YYYYMMDD, 새 줄의 늦은 신고에 쓴다). */
    record R(String k, String v, String d, int ymd) {
        String kv() {
            return k + '\u0002' + v;
        }
    }

    /** 해제 날 하나와 그 날의 새로 생긴 O 줄 수. sort는 이른 날 차례 글(못 읽은 날은 뒤). */
    static final class OEntry {
        final String sort;
        final String cday;
        int left;

        OEntry(String sort, String cday, int count) {
            this.sort = sort;
            this.cday = cday;
            this.left = count;
        }
    }

    /** 묶음 하나의 가르기 결과. oc·nc는 갈래, op·np는 짝(같음·정정)의 다른 쪽 차례, ocd는 짝지은 해제 날, derived는 다듬은 칸이 다른 같음 짝 수. */
    static final class Labels {
        int derived;
        final int[] oc;
        final int[] op;
        final String[] ocd;
        final int[] nc;
        final int[] np;

        Labels(int n, int m) {
            oc = new int[n];
            op = new int[n];
            ocd = new String[n];
            nc = new int[m];
            np = new int[m];
            java.util.Arrays.fill(oc, NONE);
            java.util.Arrays.fill(op, NONE);
            java.util.Arrays.fill(nc, NONE);
            java.util.Arrays.fill(np, NONE);
        }

        void pair(int i, int j, int c) {
            oc[i] = c;
            nc[j] = c;
            op[i] = j;
            np[j] = i;
        }
    }

    /**
     * 가르기 핵심(2.2, 2.2.1). natOld[i]는 옛 줄 i의 원문 짝에서 나온 새 줄 차례(없으면 -1), cancelMark[i]는 그 원문 짝이
     * 해제가 된 옛 줄이다. newO는 (열쇠, 값)마다 새로 생긴 O 줄(이른 날 차례)이고, 쓰면 left가 준다.
     */
    static Labels classify(List<R> o, List<R> n, int[] natOld, boolean[] cancelMark, Map<String, List<OEntry>> newO,
                           int lateFrom) {
        Labels L = new Labels(o.size(), n.size());
        // 1 같음: (열쇠, 값) 무리마다. 원문 짝 → 다듬은 칸이 같은 것 → 남은 것, 모두 page·pos 차례.
        LinkedHashMap<String, List<Integer>> go = group(o, true, null);
        LinkedHashMap<String, List<Integer>> gn = group(n, true, null);
        for (Map.Entry<String, List<Integer>> e : go.entrySet()) {
            List<Integer> nn = gn.get(e.getKey());
            if (nn == null) {
                continue;
            }
            for (int i : e.getValue()) {
                int j = natOld[i];
                if (j >= 0 && L.nc[j] == NONE && n.get(j).kv().equals(e.getKey())) {
                    L.pair(i, j, SAME);
                }
            }
            Map<String, ArrayDeque<Integer>> byD = new HashMap<>();
            for (int j : nn) {
                if (L.nc[j] == NONE) {
                    byD.computeIfAbsent(n.get(j).d(), x -> new ArrayDeque<>()).add(j);
                }
            }
            for (int i : e.getValue()) {
                if (L.oc[i] == NONE) {
                    ArrayDeque<Integer> q = byD.get(o.get(i).d());
                    if (q != null && !q.isEmpty()) {
                        L.pair(i, q.poll(), SAME);
                    }
                }
            }
            int at = 0;
            for (int i : e.getValue()) {
                if (L.oc[i] != NONE) {
                    continue;
                }
                while (at < nn.size() && L.nc[nn.get(at)] != NONE) {
                    at++;
                }
                if (at == nn.size()) {
                    break;
                }
                L.pair(i, nn.get(at), SAME);
            }
        }
        // 2 해제: (열쇠, 값)마다 남은 옛 줄(원문 짝이 해제가 된 것 먼저)과 새로 생긴 O 줄(이른 날 먼저)
        for (Map.Entry<String, List<Integer>> e : go.entrySet()) {
            List<OEntry> os = newO.get(e.getKey());
            if (os == null) {
                continue;
            }
            List<Integer> left = new ArrayList<>();
            for (int i : e.getValue()) {
                if (L.oc[i] == NONE && cancelMark[i]) {
                    left.add(i);
                }
            }
            for (int i : e.getValue()) {
                if (L.oc[i] == NONE && !cancelMark[i]) {
                    left.add(i);
                }
            }
            int at = 0;
            for (int i : left) {
                while (at < os.size() && os.get(at).left == 0) {
                    at++;
                }
                if (at == os.size()) {
                    break;
                }
                L.oc[i] = CANCEL;
                L.ocd[i] = os.get(at).cday;
                os.get(at).left--;
            }
        }
        // 3 정정: 열쇠마다 남은 옛 줄과 새 줄. 원문 짝 → 남은 것, page·pos 차례.
        LinkedHashMap<String, List<Integer>> ko = group(o, false, L.oc);
        LinkedHashMap<String, List<Integer>> kn = group(n, false, L.nc);
        for (Map.Entry<String, List<Integer>> e : ko.entrySet()) {
            List<Integer> nn = kn.get(e.getKey());
            if (nn == null) {
                continue;
            }
            for (int i : e.getValue()) {
                int j = natOld[i];
                if (j >= 0 && L.nc[j] == NONE && n.get(j).k().equals(e.getKey())) {
                    L.pair(i, j, FIX);
                }
            }
            int at = 0;
            for (int i : e.getValue()) {
                if (L.oc[i] != NONE) {
                    continue;
                }
                while (at < nn.size() && L.nc[nn.get(at)] != NONE) {
                    at++;
                }
                if (at == nn.size()) {
                    break;
                }
                L.pair(i, nn.get(at), FIX);
            }
        }
        for (int i = 0; i < o.size(); i++) {
            if (L.oc[i] == SAME && !o.get(i).d().equals(n.get(L.op[i]).d())) {
                L.derived++;
            }
        }
        // 4 늦은 신고, 5 그 밖
        for (int j = 0; j < n.size(); j++) {
            if (L.nc[j] == NONE) {
                L.nc[j] = n.get(j).ymd() >= lateFrom ? LATE : OTHER;
            }
        }
        for (int i = 0; i < o.size(); i++) {
            if (L.oc[i] == NONE) {
                L.oc[i] = OTHER;
            }
        }
        return L;
    }

    /** 무리(처음 나온 차례). byKv면 (열쇠, 값), 아니면 열쇠. taken이 있으면 아직 가르지 않은 줄만. */
    private static LinkedHashMap<String, List<Integer>> group(List<R> rows, boolean byKv, int[] taken) {
        LinkedHashMap<String, List<Integer>> g = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            if (taken != null && taken[i] != NONE) {
                continue;
            }
            g.computeIfAbsent(byKv ? rows.get(i).kv() : rows.get(i).k(), x -> new ArrayList<>()).add(i);
        }
        return g;
    }

    // ------------------------------------------------------------------ 결과

    static final class Result {
        String skipped;
        LocalDate freeze;
        int lateFrom;
        YearMonth gateLast;
        YearMonth third;
        List<String> common = new ArrayList<>();
        List<String> post = new ArrayList<>();
        String oldWindow;
        String newWindow;
        boolean sameWindow;
        long outsideOld;
        long outsideNew;
        long newO;
        long newOLeft;
        /** API → 달 → 칸. */
        final Map<String, Map<String, long[]>> cells = new TreeMap<>();
        /** 멈출 곳 달의 그 밖 갈래: API → {옛 가 나 다 라, 새 가 나 다 라}. */
        final Map<String, long[]> branch = new TreeMap<>();
        /** 멈출 곳 달 (가)의 바뀐 칸: API → (칸 이름들 → 줄 수). */
        final Map<String, Map<String, Long>> branchTags = new TreeMap<>();
        /** 멈출 곳 달 전월세: API → {(나) 더해짐, 그 가운데 계약 칸 빔, 옛 줄, 그 가운데 계약 칸 빔}. */
        final Map<String, long[]> contract = new TreeMap<>();

        long[] cell(String api, String ym) {
            return cells.computeIfAbsent(api, x -> new TreeMap<>()).computeIfAbsent(ym, x -> new long[WIDTH]);
        }

        long[] apiSum(String api, java.util.function.Predicate<String> months) {
            long[] s = new long[WIDTH];
            for (Map.Entry<String, long[]> e : cells.getOrDefault(api, Map.of()).entrySet()) {
                if (months.test(e.getKey())) {
                    for (int c = 0; c < WIDTH; c++) {
                        s[c] += e.getValue()[c];
                    }
                }
            }
            return s;
        }

        long[] monthSum(String ym) {
            long[] s = new long[WIDTH];
            for (Map<String, long[]> m : cells.values()) {
                long[] v = m.get(ym);
                if (v != null) {
                    for (int c = 0; c < WIDTH; c++) {
                        s[c] += v[c];
                    }
                }
            }
            return s;
        }

        long[] total() {
            long[] s = new long[WIDTH];
            for (String api : cells.keySet()) {
                long[] v = apiSum(api, x -> true);
                for (int c = 0; c < WIDTH; c++) {
                    s[c] += v[c];
                }
            }
            return s;
        }
    }

    // ------------------------------------------------------------------ 판 둘을 가른다

    /** 옛 판 줄 하나(묶음마다 모아 둔다). kvd는 열쇠 \u0002 값 \u0002 다듬은 칸. */
    private record OldRow(String kvd, String page, int pos) {}

    static Result run(Side a, Side b, RawDiff.Result raw, FileDiff.Sink sink) throws IOException {
        Result r = new Result();
        r.oldWindow = a.info.fields.getOrDefault("창", "");
        r.newWindow = b.info.fields.getOrDefault("창", "");
        String received = a.info.fields.getOrDefault("받은 시각", "");
        try {
            r.freeze = LocalDate.parse(received.substring(0, 10));
        } catch (RuntimeException e) {
            r.skipped = "옛 판의 받은 시각을 읽지 못해 가르지 않았다";
            return r;
        }
        List<String> wa = months(r.oldWindow);
        List<String> wb = months(r.newWindow);
        if (wa == null || wb == null) {
            r.skipped = "판의 창을 읽지 못해 가르지 않았다";
            return r;
        }
        Set<String> inB = new HashSet<>(wb);
        for (String ym : wa) {
            if (inB.contains(ym)) {
                r.common.add(ym);
            }
        }
        r.sameWindow = wa.equals(wb);
        r.lateFrom = ymd(r.freeze.minusDays(30));
        r.gateLast = YearMonth.from(r.freeze).minusMonths(4);
        YearMonth oldLast = YearMonth.parse(wa.get(wa.size() - 1), YM);
        r.third = oldLast.minusMonths(2);
        // 바뀐 몫 달: 멈출 곳 달 뒤부터(셋째 달이 그보다 앞이면 셋째 달부터) 겹치는 달 끝까지
        YearMonth start = r.gateLast.plusMonths(1);
        if (r.third.isBefore(start)) {
            start = r.third;
        }
        for (String ym : r.common) {
            if (!YearMonth.parse(ym, YM).isBefore(start)) {
                r.post.add(ym);
            }
        }
        Set<String> common = new HashSet<>(r.common);
        Map<String, Map<String, List<OEntry>>> newO = newCancels(a, b, common, r);
        LocalDate f30 = r.freeze.minusDays(30);
        // 옛 판 줄을 묶음마다 모은다
        Map<String, List<OldRow>> olds = new LinkedHashMap<>();
        Map<String, String> pageNames = new HashMap<>();
        try (Side.Opened in = a.open("replay_trades_v1.csv")) {
            CsvRows rows = in.rows();
            head(rows, a);
            List<String> row;
            while ((row = rows.next()) != null) {
                width(row, a);
                if (!common.contains(row.get(2))) {
                    r.outsideOld++;
                    continue;
                }
                olds.computeIfAbsent(bundle(row), x -> new ArrayList<>())
                        .add(new OldRow(kvd(row), pageNames.computeIfAbsent(row.get(3), x -> x), Integer.parseInt(row.get(4))));
            }
            in.finish();
        }
        // 새 판 줄을 차례로 읽으며 묶음마다 가른다(묶음마다 모여 있어야 한다)
        int[] pairNo = {0};
        try (Side.Opened in = b.open("replay_trades_v1.csv")) {
            CsvRows rows = in.rows();
            head(rows, b);
            Set<String> done = new HashSet<>();
            String cur = null;
            List<List<String>> buf = new ArrayList<>();
            List<String> row;
            while ((row = rows.next()) != null) {
                width(row, b);
                if (!common.contains(row.get(2))) {
                    r.outsideNew++;
                    continue;
                }
                String bk = bundle(row);
                if (!bk.equals(cur)) {
                    if (cur != null) {
                        one(r, cur, olds.remove(cur), buf, raw, newO, f30, sink, pairNo);
                        done.add(cur);
                    }
                    if (done.contains(bk)) {
                        throw new Stop("새 판 " + b.id + "의 replay_trades_v1.csv 줄이 묶음마다 모여 있지 않다(가르지 못한다)");
                    }
                    cur = bk;
                    buf = new ArrayList<>();
                }
                buf.add(row);
            }
            if (cur != null) {
                one(r, cur, olds.remove(cur), buf, raw, newO, f30, sink, pairNo);
            }
            in.finish();
        }
        for (Map.Entry<String, List<OldRow>> e : olds.entrySet()) {
            one(r, e.getKey(), e.getValue(), List.of(), raw, newO, f30, sink, pairNo);
        }
        for (Map<String, List<OEntry>> m : newO.values()) {
            for (List<OEntry> l : m.values()) {
                for (OEntry x : l) {
                    r.newOLeft += x.left;
                }
            }
        }
        return r;
    }

    /** cancels 두 판에서 (열쇠, 값, cdeal_day)마다 새로 생긴 O 줄. 묶음 → (열쇠, 값) → 이른 날 차례. */
    private static Map<String, Map<String, List<OEntry>>> newCancels(Side a, Side b, Set<String> common, Result r)
            throws IOException {
        Map<String, Integer> old = new HashMap<>();
        try (Side.Opened in = a.open("cancels_v1.csv")) {
            CsvRows rows = in.rows();
            cancelHead(rows, a);
            List<String> row;
            while ((row = rows.next()) != null) {
                cancelWidth(row, a);
                if (common.contains(row.get(2))) {
                    old.merge(String.join("\u0001", row), 1, Integer::sum);
                }
            }
            in.finish();
        }
        Map<String, Map<String, TreeMap<String, OEntry>>> out = new HashMap<>();
        try (Side.Opened in = b.open("cancels_v1.csv")) {
            CsvRows rows = in.rows();
            cancelHead(rows, b);
            List<String> row;
            while ((row = rows.next()) != null) {
                cancelWidth(row, b);
                if (!common.contains(row.get(2))) {
                    continue;
                }
                String whole = String.join("\u0001", row);
                Integer c = old.get(whole);
                if (c != null) {
                    if (c == 1) {
                        old.remove(whole);
                    } else {
                        old.put(whole, c - 1);
                    }
                    continue;
                }
                r.newO++;
                String k = String.join("\u0001", row.subList(0, 11));
                String v = String.join("\u0001", row.subList(11, 14));
                String cday = row.get(14);
                LocalDate d = cday(cday);
                String sort = d == null ? "1" + cday : "0" + d;
                OEntry x = out.computeIfAbsent(row.get(0) + "|" + row.get(1) + "|" + row.get(2), z -> new HashMap<>())
                        .computeIfAbsent(k + '\u0002' + v, z -> new TreeMap<>())
                        .computeIfAbsent(sort, z -> new OEntry(sort, cday, 0));
                x.left++;
            }
            in.finish();
        }
        Map<String, Map<String, List<OEntry>>> res = new HashMap<>();
        for (Map.Entry<String, Map<String, TreeMap<String, OEntry>>> e : out.entrySet()) {
            Map<String, List<OEntry>> m = new HashMap<>();
            e.getValue().forEach((kv, t) -> m.put(kv, new ArrayList<>(t.values())));
            res.put(e.getKey(), m);
        }
        return res;
    }

    /** 묶음 하나를 가르고 센다. */
    private static void one(Result r, String bk, List<OldRow> oldRows, List<List<String>> newRows, RawDiff.Result raw,
                            Map<String, Map<String, List<OEntry>>> newO, LocalDate f30, FileDiff.Sink sink, int[] pairNo)
            throws IOException {
        List<OldRow> or = oldRows == null ? List.of() : oldRows;
        RawDiff.Items it = raw.items.get(bk);
        if (it == null) {
            throw new Stop("재생 줄의 묶음이 원문에 없다(가르지 못한다)");
        }
        String api = bk.substring(0, bk.indexOf('|'));
        String ym = bk.substring(bk.lastIndexOf('|') + 1);
        List<R> o = new ArrayList<>(or.size());
        int[] ia = new int[or.size()];
        for (int i = 0; i < or.size(); i++) {
            OldRow x = or.get(i);
            String[] p = x.kvd().split("\u0002", -1);
            o.add(new R(p[0], p[1], p[2], 0));
            ia[i] = it.index(0, x.page(), x.pos());
            if (ia[i] < 0) {
                throw new Stop("옛 판 재생 줄의 page·pos가 원문 항목과 맞지 않는다(가르지 못한다)");
            }
        }
        List<R> n = new ArrayList<>(newRows.size());
        int[] ib = new int[newRows.size()];
        int[] rowOfB = new int[it.size(1)];
        java.util.Arrays.fill(rowOfB, -1);
        for (int j = 0; j < newRows.size(); j++) {
            List<String> row = newRows.get(j);
            String[] p = kvd(row).split("\u0002", -1);
            n.add(new R(p[0], p[1], p[2], Integer.parseInt(row.get(2)) * 100 + Integer.parseInt(row.get(5))));
            ib[j] = it.index(1, row.get(3), Integer.parseInt(row.get(4)));
            if (ib[j] < 0) {
                throw new Stop("새 판 재생 줄의 page·pos가 원문 항목과 맞지 않는다(가르지 못한다)");
            }
            rowOfB[ib[j]] = j;
        }
        int[] natOld = new int[o.size()];
        boolean[] cancelMark = new boolean[o.size()];
        for (int i = 0; i < o.size(); i++) {
            int pb = it.partner(0, ia[i]);
            natOld[i] = pb >= 0 ? rowOfB[pb] : -1;
            cancelMark[i] = pb >= 0 && it.kind(0, ia[i]) == RawDiff.Items.CHANGED && it.has(1, pb, RawDiff.Items.CANCELLED)
                    && !it.has(0, ia[i], RawDiff.Items.CANCELLED);
        }
        Labels L = classify(o, n, natOld, cancelMark, newO.getOrDefault(bk, Map.of()), r.lateFrom);
        // 센다
        long[] cell = r.cell(api, ym);
        boolean gate = !YearMonth.parse(ym, YM).isAfter(r.gateLast);
        boolean rent = RENT_APIS.contains(api);
        cell[OLD] += o.size();
        cell[NEW] += n.size();
        cell[DERIVED] += L.derived;
        for (int i = 0; i < o.size(); i++) {
            switch (L.oc[i]) {
                case SAME -> {
                    cell[SAME_N]++;
                    if (!o.get(i).d().equals(n.get(L.op[i]).d())) {
                        int no = ++pairNo[0];
                        detail(sink, "옛", "같음(다듬은 칸 다름)", String.valueOf(no), it, 0, ia[i], "-", o.get(i), or.get(i).page(),
                                or.get(i).pos(), rent);
                        List<String> nr = newRows.get(L.op[i]);
                        detail(sink, "새", "같음(다듬은 칸 다름)", String.valueOf(no), it, 1, ib[L.op[i]], "-", n.get(L.op[i]), nr.get(3),
                                Integer.parseInt(nr.get(4)), rent);
                    }
                }
                case CANCEL -> {
                    LocalDate d = cday(L.ocd[i]);
                    int c = d == null ? C_UNKNOWN : !d.isBefore(r.freeze) ? C_AFTER : !d.isBefore(f30) ? C_30 : C_EARLY;
                    cell[c]++;
                    detail(sink, "옛", "해제(" + bucket(c) + ")", L.ocd[i], it, 0, ia[i], "-", o.get(i), or.get(i).page(),
                            or.get(i).pos(), rent);
                }
                case FIX -> {
                    cell[FIX_N]++;
                    int no = ++pairNo[0];
                    detail(sink, "옛", "정정", String.valueOf(no), it, 0, ia[i], "-", o.get(i), or.get(i).page(), or.get(i).pos(),
                            rent);
                    List<String> nr = newRows.get(L.op[i]);
                    detail(sink, "새", "정정", String.valueOf(no), it, 1, ib[L.op[i]], "-", n.get(L.op[i]), nr.get(3),
                            Integer.parseInt(nr.get(4)), rent);
                }
                default -> {
                    cell[OTHER_OLD]++;
                    String br = branchOf(it, 0, ia[i]);
                    if (gate) {
                        countBranch(r, api, 0, br, it, 0, ia[i]);
                    }
                    detail(sink, "옛", "그 밖", "-", it, 0, ia[i], br, o.get(i), or.get(i).page(), or.get(i).pos(), rent);
                }
            }
            if (gate && rent) {
                long[] c = r.contract.computeIfAbsent(api, x -> new long[4]);
                c[2]++;
                if (it.has(0, ia[i], RawDiff.Items.NO_CONTRACT)) {
                    c[3]++;
                }
            }
        }
        for (int j = 0; j < n.size(); j++) {
            List<String> nr = newRows.get(j);
            if (L.nc[j] == LATE) {
                cell[LATE_N]++;
                detail(sink, "새", "늦은 신고", "-", it, 1, ib[j], "-", n.get(j), nr.get(3), Integer.parseInt(nr.get(4)), rent);
            } else if (L.nc[j] == OTHER) {
                cell[OTHER_NEW]++;
                String br = branchOf(it, 1, ib[j]);
                if (gate) {
                    countBranch(r, api, 1, br, it, 1, ib[j]);
                    if (rent && it.kind(1, ib[j]) == RawDiff.Items.ONLY) {
                        long[] c = r.contract.computeIfAbsent(api, x -> new long[4]);
                        c[0]++;
                        if (it.has(1, ib[j], RawDiff.Items.NO_CONTRACT)) {
                            c[1]++;
                        }
                    }
                }
                detail(sink, "새", "그 밖", "-", it, 1, ib[j], br, n.get(j), nr.get(3), Integer.parseInt(nr.get(4)), rent);
            }
        }
    }

    /** 그 밖 줄의 갈래: (가) 원문 짝이 있고 줄 칸이 바뀜, (나) 원문 짝이 없음, (다) 원문이 같음, (라) 줄 칸은 그대로. */
    static String branchOf(RawDiff.Items it, int side, int i) {
        int k = it.kind(side, i);
        if (k == RawDiff.Items.ONLY) {
            return "나";
        }
        if (k == RawDiff.Items.SAME) {
            return "다";
        }
        for (String t : it.tags(side, i).split("\\+")) {
            if (ROW_TAGS.contains(t)) {
                return "가";
            }
        }
        return "라";
    }

    private static void countBranch(Result r, String api, int side, String br, RawDiff.Items it, int s, int i) {
        int at = side * 4 + java.util.Arrays.asList(BRANCH).indexOf(br);
        r.branch.computeIfAbsent(api, x -> new long[8])[at]++;
        if (br.equals("가")) {
            r.branchTags.computeIfAbsent(api, x -> new TreeMap<>()).merge(it.tags(s, i), 1L, Long::sum);
        }
    }

    private static void detail(FileDiff.Sink sink, String side, String kind, String extra, RawDiff.Items it, int s, int i,
                               String branch, R row, String page, int pos, boolean rent) throws IOException {
        int k = it.kind(s, i);
        String status = k == RawDiff.Items.SAME ? "같음" : k == RawDiff.Items.CHANGED ? "바뀜" : (s == 0 ? "옛에만" : "새에만");
        String tags = it.tags(s, i) == null ? "-" : it.tags(s, i);
        String contract = rent ? (it.has(s, i, RawDiff.Items.NO_CONTRACT) ? "1" : "0") : "-";
        String[] kk = row.k().split("\u0001", -1);
        String[] vv = row.v().split("\u0001", -1);
        String[] dd = row.d().split("\u0001", -1);
        List<String> cells = new ArrayList<>(List.of(side, kind, extra, status, tags, branch, contract));
        cells.addAll(List.of(kk[0], kk[1], kk[2], page, String.valueOf(pos), kk[3], kk[4], dd[0], dd[1], dd[2], kk[5], kk[6], kk[7],
                kk[8], kk[9], vv[0], vv[1], vv[2], kk[10]));
        sink.row("plan4", cells.get(0), cells.subList(1, cells.size()));
    }

    static String bucket(int c) {
        return switch (c) {
            case C_AFTER -> "얼린 날과 그 뒤";
            case C_30 -> "앞 30일 안";
            case C_EARLY -> "그보다 앞";
            default -> "날 모름";
        };
    }

    // ------------------------------------------------------------------ 화면

    static void print(PrintStream out, Result r, FileDiff.Result f) {
        if (r.skipped != null) {
            out.println("[가르기] " + r.skipped);
            return;
        }
        String g = r.gateLast.format(YM);
        out.println("[가르기] f판 4단계 규칙: 열쇠 열한 칸과 값 셋으로 같음 → 해제 → 정정 → 늦은 신고 → 그 밖. 수만 낸다");
        out.println("[가르기] 얼린 날 " + r.freeze + "(옛 판 받은 첫날) | 늦은 신고: 계약일 " + r.freeze.minusDays(30) + "부터 | 멈출 곳 달: "
                + g + "까지 | 가르는 달: " + range(r.common) + "(두 판 창이 겹치는 달), 그 밖 달의 줄 옛 " + r.outsideOld + " 새 "
                + r.outsideNew);
        long[] t = r.total();
        long cancel = t[C_AFTER] + t[C_30] + t[C_EARLY] + t[C_UNKNOWN];
        out.println("[가르기] 옛 " + t[OLD] + " = 같음 " + t[SAME_N] + " + 해제 " + cancel + " + 정정 " + t[FIX_N] + " + 그 밖 빠짐 "
                + t[OTHER_OLD]);
        out.println("[가르기] 새 " + t[NEW] + " = 같음 " + t[SAME_N] + " + 정정 " + t[FIX_N] + " + 늦은 신고 " + t[LATE_N]
                + " + 그 밖 더해짐 " + t[OTHER_NEW]);
        out.println("[가르기] 해제 " + cancel + ": 얼린 날과 그 뒤 " + t[C_AFTER] + ", 앞 30일 안 " + t[C_30] + ", 그보다 앞 " + t[C_EARLY]
                + ", 날 모름 " + t[C_UNKNOWN] + " | 새로 생긴 해제 줄 " + r.newO + "(짝 없이 남은 것 " + r.newOLeft + ") | 다듬은 칸 다름 "
                + t[DERIVED]);
        out.println("[가르기] 셈 대기: " + checks(r, f, t, cancel));
        String head = "옛 새 | 같음 | 해제(뒤 앞30 그앞 모름) | 정정 | 늦은 신고 | 그 밖(빠짐 더해짐) | 다듬은 칸 다름";
        out.println("[가르기 API마다] " + head);
        for (String api : apis(r)) {
            out.println(api + " " + cellRow(r.apiSum(api, x -> true)));
        }
        out.println("[가르기 달마다] " + head);
        for (String ym : r.common) {
            out.println(ym + " " + cellRow(r.monthSum(ym)));
        }
        // 멈출 곳
        out.println("[멈출 곳] " + g + "까지 API마다: (그 밖 빠짐 + 그 밖 더해짐) ÷ 옛 줄. 0.1%를 넘으면 넘음(f판: 멈추고 본다)");
        List<String> over = new ArrayList<>();
        for (String api : apis(r)) {
            long[] s = r.apiSum(api, ym -> !YearMonth.parse(ym, YM).isAfter(r.gateLast));
            long x = s[OTHER_OLD] + s[OTHER_NEW];
            if (s[OLD] == 0) {
                out.println(api + " " + s[OTHER_OLD] + " + " + s[OTHER_NEW] + " = " + x + " ÷ 0 = - (옛 줄 0, 셈 안 함)");
                continue;
            }
            boolean o = overGate(x, s[OLD]);
            if (o) {
                over.add(api);
            }
            out.println(api + " " + s[OTHER_OLD] + " + " + s[OTHER_NEW] + " = " + x + " ÷ " + s[OLD] + " = " + pct(x, s[OLD], 4) + "% "
                    + (o ? "넘음" : "안 넘음"));
        }
        out.println("[멈출 곳] 넘은 API " + over.size() + "개" + (over.isEmpty() ? "" : ": " + String.join(", ", over)
                + " → 멈추고 본다(f판). 먼저 [그 밖 갈래]를 본다"));
        // 바뀐 몫
        String third = r.third.format(YM);
        out.println("[바뀐 몫] (정정 + 늦은 신고 + 그 밖 더해짐) ÷ 그 달 옛 줄(%). 셋째 달(잠정 두 달 바로 앞)은 " + third);
        out.println("API " + String.join(" ", r.post));
        List<String> thirdOver = new ArrayList<>();
        for (String api : apis(r)) {
            StringBuilder b = new StringBuilder(api);
            for (String ym : r.post) {
                long[] c = r.cells.getOrDefault(api, Map.of()).getOrDefault(ym, new long[WIDTH]);
                long x = c[FIX_N] + c[LATE_N] + c[OTHER_NEW];
                b.append(' ').append(c[OLD] == 0 ? "-" : pct(x, c[OLD], 2));
                if (ym.equals(third) && c[OLD] > 0 && overThird(x, c[OLD])) {
                    thirdOver.add(api + " " + pct(x, c[OLD], 2) + "%");
                }
            }
            out.println(b);
        }
        out.println("[바뀐 몫] 셋째 달 " + third + "이 1%를 넘는 API: " + (thirdOver.isEmpty() ? "없음" : String.join(", ", thirdOver)));
        // 그 밖 갈래
        out.println("[그 밖 갈래] " + g + "까지. (가) 원문 짝이 있고 줄 칸이 바뀜 (나) 원문 짝이 없음(옛은 사라짐, 새는 새로 생김)"
                + " (다) 원문이 그대로(0이어야) (라) 원문 짝이 있으나 줄 칸은 그대로(0이어야)");
        for (String api : apis(r)) {
            long[] s = r.apiSum(api, ym -> !YearMonth.parse(ym, YM).isAfter(r.gateLast));
            long[] b = r.branch.getOrDefault(api, new long[8]);
            out.println(api + " 빠짐 " + s[OTHER_OLD] + " = 가 " + b[0] + " + 나 " + b[1] + " + 다 " + b[2] + " + 라 " + b[3]
                    + " | 더해짐 " + s[OTHER_NEW] + " = 가 " + b[4] + " + 나 " + b[5] + " + 다 " + b[6] + " + 라 " + b[7]);
        }
        List<String> tagParts = new ArrayList<>();
        for (String api : apis(r)) {
            Map<String, Long> m = r.branchTags.get(api);
            if (m != null && !m.isEmpty()) {
                tagParts.add(api + ": " + VersionDiff.topTags(m, 8));
            }
        }
        out.println("[그 밖 갈래] (가)의 바뀐 칸(빠짐과 더해짐 줄 수, 많은 차례): " + (tagParts.isEmpty() ? "없음" : String.join(" | ", tagParts)));
        out.println("[그 밖 갈래] 확정일자 어림(확인한 것 아님): 전월세 (나) 더해짐 가운데 계약 구분·기간 칸이 둘 다 빈 것 | 같은 달 옛 줄 가운데"
                + " 그런 것의 몫");
        for (String api : RENT_APIS) {
            long[] c = r.contract.getOrDefault(api, new long[4]);
            out.println(api + " " + c[1] + "/" + c[0] + (c[0] == 0 ? "" : "(" + pct(c[1], c[0], 2) + "%)") + " | "
                    + (c[2] == 0 ? "-" : pct(c[3], c[2], 2) + "%"));
        }
    }

    private static String checks(Result r, FileDiff.Result f, long[] t, long cancel) {
        List<String> bad = new ArrayList<>();
        for (String api : apis(r)) {
            long[] s = r.apiSum(api, x -> true);
            long cc = s[C_AFTER] + s[C_30] + s[C_EARLY] + s[C_UNKNOWN];
            if (s[OLD] != s[SAME_N] + cc + s[FIX_N] + s[OTHER_OLD] || s[NEW] != s[SAME_N] + s[FIX_N] + s[LATE_N] + s[OTHER_NEW]) {
                bad.add(api + " 두 식");
            }
        }
        StringBuilder b = new StringBuilder(bad.isEmpty() ? "API마다 두 식 맞음" : "다름(" + String.join(", ", bad) + ")");
        if (!r.sameWindow || f == null) {
            return b.append(", 두 판 창이 달라 다섯 파일 대기와는 잇지 않는다").toString();
        }
        b.append(", 같음 − 다듬은 칸 다름 = replay_trades 같음 ").append(ok(t[SAME_N] - t[DERIVED] == f.trades.same));
        b.append(", 해제 + 정정 + 그 밖 빠짐 + 다듬은 칸 다름 = 옛에만 ")
                .append(ok(cancel + t[FIX_N] + t[OTHER_OLD] + t[DERIVED] == f.trades.onlyOld));
        b.append(", 정정 + 늦은 신고 + 그 밖 더해짐 + 다듬은 칸 다름 = 새에만 ")
                .append(ok(t[FIX_N] + t[LATE_N] + t[OTHER_NEW] + t[DERIVED] == f.trades.onlyNew));
        b.append(", 새로 생긴 해제 줄 = cancels 새에만 ").append(ok(r.newO == f.cancels.onlyNew));
        return b.toString();
    }

    private static String ok(boolean x) {
        return x ? "맞음" : "다름";
    }

    private static String cellRow(long[] c) {
        return c[OLD] + " " + c[NEW] + " | " + c[SAME_N] + " | " + c[C_AFTER] + " " + c[C_30] + " " + c[C_EARLY] + " " + c[C_UNKNOWN]
                + " | " + c[FIX_N] + " | " + c[LATE_N] + " | " + c[OTHER_OLD] + " " + c[OTHER_NEW] + " | " + c[DERIVED];
    }

    /** API 차례: 받는 차례(Cleaner.APIS), 그 밖은 이름 차례. */
    private static List<String> apis(Result r) {
        Set<String> all = new TreeSet<>(r.cells.keySet());
        List<String> out = new ArrayList<>();
        for (String a : Cleaner.APIS) {
            all.remove(a);
            out.add(a);
        }
        out.addAll(all);
        return out;
    }

    /** 멈출 곳(f판): (빠짐 + 더해짐) ÷ 옛 줄이 0.1%를 넘는가(정수로 댄다). */
    static boolean overGate(long x, long old) {
        return x * 1000 > old;
    }

    /** 셋째 달의 바뀐 몫이 1%를 넘는가(5단계 d판 9절). */
    static boolean overThird(long x, long old) {
        return x * 100 > old;
    }

    static String pct(long x, long n, int scale) {
        return BigDecimal.valueOf(x).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(n), scale, RoundingMode.HALF_UP)
                .toPlainString();
    }

    private static String range(List<String> ms) {
        return ms.isEmpty() ? "없음" : ms.get(0) + "~" + ms.get(ms.size() - 1);
    }

    // ------------------------------------------------------------------ 작은 것들

    /** "202311~202610" → 그 달들. 못 읽으면 null. */
    static List<String> months(String w) {
        Matcher m = Pattern.compile("(\\d{6})~(\\d{6})").matcher(w);
        if (!m.matches()) {
            return null;
        }
        YearMonth a = YearMonth.parse(m.group(1), YM);
        YearMonth b = YearMonth.parse(m.group(2), YM);
        List<String> out = new ArrayList<>();
        for (YearMonth x = a; !x.isAfter(b); x = x.plusMonths(1)) {
            out.add(x.format(YM));
        }
        return out.isEmpty() ? null : out;
    }

    static int ymd(LocalDate d) {
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    /** "26.11.25" → 2026-11-25. 못 읽으면 null. */
    static LocalDate cday(String s) {
        Matcher m = CDAY.matcher(s == null ? "" : s.strip());
        if (!m.matches()) {
            return null;
        }
        try {
            return LocalDate.of(2000 + Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String bundle(List<String> row) {
        return row.get(0) + "|" + row.get(1) + "|" + row.get(2);
    }

    private static String kvd(List<String> row) {
        return join(row, KEY) + '\u0002' + join(row, VALUE) + '\u0002' + join(row, DERIVED_COLS);
    }

    private static String join(List<String> row, int[] cols) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) {
                s.append('\u0001');
            }
            s.append(row.get(cols[i]));
        }
        return s.toString();
    }

    private static void head(CsvRows in, Side s) throws IOException {
        List<String> h = in.next();
        if (h == null || !h.equals(TradeStore.TRADE_HEADER)) {
            throw new Stop(s.label + " 판 " + s.id + "의 replay_trades_v1.csv: 머리줄이 다르다");
        }
    }

    private static void width(List<String> row, Side s) {
        if (row.size() != TradeStore.TRADE_HEADER.size()) {
            throw new Stop(s.label + " 판 " + s.id + "의 replay_trades_v1.csv: 칸 수가 다른 줄이 있다");
        }
    }

    private static void cancelHead(CsvRows in, Side s) throws IOException {
        List<String> h = in.next();
        if (h == null || !h.equals(Cleaner.CANCEL_HEADER)) {
            throw new Stop(s.label + " 판 " + s.id + "의 cancels_v1.csv: 머리줄이 다르다");
        }
    }

    private static void cancelWidth(List<String> row, Side s) {
        if (row.size() != Cleaner.CANCEL_HEADER.size()) {
            throw new Stop(s.label + " 판 " + s.id + "의 cancels_v1.csv: 칸 수가 다른 줄이 있다");
        }
    }
}
