package com.zipinfo.data.diff;

import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.Cleaner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 두 판의 다섯 파일을 댄다(4단계 설계 a판 3.3). 읽기만 하고, 읽은 바이트로 version.txt의 해시를 함께 댄다.
 * <ul>
 * <li>replay_trades: page·pos를 뺀 줄의 모임(겹치면 그 수만큼)으로 댄다. 새 신고가 끼면 쪽 안 자리가 밀려서다.</li>
 * <li>cancels: 줄 전체의 모임으로 댄다.</li>
 * <li>replay_bundles: 묶음(api, resp, ym)마다 items·kept·dropped·unresolved를 댄다.</li>
 * <li>validity: (area, api, ym, code)마다 판정(valid, prescription, case)과 count를 댄다.</li>
 * <li>summary: "이름…\t값" 줄의 값을 댄다.</li>
 * </ul>
 */
public final class FileDiff {
    /** 달·API마다 세는 칸. */
    public static final int T_OLD = 0;
    public static final int T_NEW = 1;
    public static final int C_OLD = 2;
    public static final int C_NEW = 3;
    public static final int B_DIFF = 4;
    public static final int V_JUDGE = 5;
    public static final int WIDTH = 6;

    private FileDiff() {}

    /** 줄 모임의 수. */
    public static final class Rows {
        public long oldRows;
        public long newRows;
        public long same;
        public long onlyOld;
        public long onlyNew;
    }

    public static final class Result {
        public final Rows trades = new Rows();
        public final Rows cancels = new Rows();
        public long bundlesOld;
        public long bundlesNew;
        public long bundlesChanged;
        public long bundlesOnlyOld;
        public long bundlesOnlyNew;
        public long itemsChanged;
        public long keptChanged;
        public long droppedChanged;
        public long unresolvedChanged;
        public long validityOld;
        public long validityNew;
        public long validitySame;
        public long validityCountOnly;
        public long validityJudge;
        public long validityOnlyOld;
        public long validityOnlyNew;
        public long toInvalid;
        public long toValid;
        /** "옛 case→새 case" → 줄 수. */
        public final Map<String, Long> caseChanges = new TreeMap<>();
        /** summary에서 값이 다른 줄: {이름, 옛 값, 새 값}. */
        public final List<String[]> summary = new ArrayList<>();
        /** 판에 든 지번 검색 사본의 줄 수(머리줄 빼고). 없으면 -1. */
        public long jibunOld = -1;
        public long jibunNew = -1;
        public final Map<String, long[]> byMonth = new TreeMap<>();
        public final Map<String, long[]> byApi = new TreeMap<>();

        void bump(String api, String ym, int col, long n) {
            byMonth.computeIfAbsent(ym, x -> new long[WIDTH])[col] += n;
            byApi.computeIfAbsent(api, x -> new long[WIDTH])[col] += n;
        }
    }

    /** 자세한 것을 받는 곳(판 밖 파일). file: trades·cancels·bundles·validity·summary. */
    public interface Sink {
        void row(String file, String kind, List<String> cells) throws IOException;
    }

    static Result compare(Side a, Side b, Sink sink) throws IOException {
        Result r = new Result();
        multiset(r, a, b, "replay_trades_v1.csv", TradeStore.TRADE_HEADER, List.of("page", "pos"), r.trades, T_OLD, T_NEW,
                "trades", sink);
        multiset(r, a, b, "cancels_v1.csv", Cleaner.CANCEL_HEADER, List.of(), r.cancels, C_OLD, C_NEW, "cancels", sink);
        bundles(r, a, b, sink);
        validity(r, a, b, sink);
        summary(r, a, b, sink);
        if (a.has("juso_jibun.csv") && b.has("juso_jibun.csv")) {
            r.jibunOld = count(a, "juso_jibun.csv");
            r.jibunNew = count(b, "juso_jibun.csv");
        }
        return r;
    }

    // ------------------------------------------------------------------ 줄 모임(replay_trades, cancels)

    private static void multiset(Result r, Side a, Side b, String name, List<String> header, List<String> drop, Rows rows,
                                 int colOld, int colNew, String file, Sink sink) throws IOException {
        List<Integer> keep = new ArrayList<>();
        for (int k = 0; k < header.size(); k++) {
            if (!drop.contains(header.get(k))) {
                keep.add(k);
            }
        }
        int api = keep.indexOf(header.indexOf("api"));
        int ym = keep.indexOf(header.indexOf("ym"));
        Map<String, Integer> old = new LinkedHashMap<>();
        try (Side.Opened o = a.open(name)) {
            CsvRows in = o.rows();
            head(in, header, a, name);
            List<String> row;
            while ((row = in.next()) != null) {
                width(row, header, a, name);
                old.merge(key(row, keep), 1, Integer::sum);
                rows.oldRows++;
            }
            o.finish();
        }
        try (Side.Opened o = b.open(name)) {
            CsvRows in = o.rows();
            head(in, header, b, name);
            List<String> row;
            while ((row = in.next()) != null) {
                width(row, header, b, name);
                rows.newRows++;
                String k = key(row, keep);
                Integer c = old.get(k);
                if (c != null) {
                    if (c == 1) {
                        old.remove(k);
                    } else {
                        old.put(k, c - 1);
                    }
                    rows.same++;
                } else {
                    List<String> cells = pick(row, keep);
                    rows.onlyNew++;
                    r.bump(cells.get(api), cells.get(ym), colNew, 1);
                    sink.row(file, "새에만", cells);
                }
            }
            o.finish();
        }
        for (Map.Entry<String, Integer> e : old.entrySet()) {
            List<String> cells = List.of(e.getKey().split("\u0001", -1));
            rows.onlyOld += e.getValue();
            r.bump(cells.get(api), cells.get(ym), colOld, e.getValue());
            for (int c = 0; c < e.getValue(); c++) {
                sink.row(file, "옛에만", cells);
            }
        }
    }

    /** 남길 칸을 \1로 잇는다(CSV 칸에 \1은 오지 않는다: 원문이 XML이다). */
    private static String key(List<String> row, List<Integer> keep) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < keep.size(); i++) {
            if (i > 0) {
                s.append('\u0001');
            }
            s.append(row.get(keep.get(i)));
        }
        return s.toString();
    }

    private static List<String> pick(List<String> row, List<Integer> keep) {
        List<String> out = new ArrayList<>(keep.size());
        for (int k : keep) {
            out.add(row.get(k));
        }
        return out;
    }

    // ------------------------------------------------------------------ replay_bundles

    private static void bundles(Result r, Side a, Side b, Sink sink) throws IOException {
        String name = "replay_bundles_v1.csv";
        List<String> header = TradeStore.BUNDLE_HEADER;
        Map<String, List<String>> old = new LinkedHashMap<>();
        for (List<String> row : all(a, name, header)) {
            old.put(row.get(0) + "|" + row.get(1) + "|" + row.get(2), row);
            r.bundlesOld++;
        }
        for (List<String> row : all(b, name, header)) {
            r.bundlesNew++;
            List<String> o = old.remove(row.get(0) + "|" + row.get(1) + "|" + row.get(2));
            if (o == null) {
                r.bundlesOnlyNew++;
                r.bump(row.get(0), row.get(2), B_DIFF, 1);
                sink.row("bundles", "새에만", row);
                continue;
            }
            if (o.equals(row)) {
                continue;
            }
            r.bundlesChanged++;
            r.itemsChanged += o.get(3).equals(row.get(3)) ? 0 : 1;
            r.keptChanged += o.get(4).equals(row.get(4)) ? 0 : 1;
            r.droppedChanged += o.get(5).equals(row.get(5)) ? 0 : 1;
            r.unresolvedChanged += o.get(6).equals(row.get(6)) ? 0 : 1;
            r.bump(row.get(0), row.get(2), B_DIFF, 1);
            List<String> cells = new ArrayList<>(row.subList(0, 3));
            cells.addAll(o.subList(3, o.size()));
            cells.addAll(row.subList(3, row.size()));
            sink.row("bundles", "바뀜", cells);
        }
        for (List<String> o : old.values()) {
            r.bundlesOnlyOld++;
            r.bump(o.get(0), o.get(2), B_DIFF, 1);
            sink.row("bundles", "옛에만", o);
        }
    }

    // ------------------------------------------------------------------ validity

    private static void validity(Result r, Side a, Side b, Sink sink) throws IOException {
        String name = "validity_v1.csv";
        List<String> header = ValidityTable.HEADER;
        Map<String, List<String>> old = new LinkedHashMap<>();
        for (List<String> row : all(a, name, header)) {
            old.put(row.get(0) + "|" + row.get(1) + "|" + row.get(2) + "|" + row.get(3), row);
            r.validityOld++;
        }
        for (List<String> row : all(b, name, header)) {
            r.validityNew++;
            List<String> o = old.remove(row.get(0) + "|" + row.get(1) + "|" + row.get(2) + "|" + row.get(3));
            if (o == null) {
                r.validityOnlyNew++;
                r.bump(row.get(1), row.get(2), V_JUDGE, 1);
                sink.row("validity", "새에만", row);
                continue;
            }
            if (o.equals(row)) {
                r.validitySame++;
                continue;
            }
            List<String> cells = new ArrayList<>(row.subList(0, 4));
            cells.addAll(o.subList(4, o.size()));
            cells.addAll(row.subList(4, row.size()));
            if (o.subList(5, 8).equals(row.subList(5, 8))) {
                r.validityCountOnly++;
                sink.row("validity", "건수만 바뀜", cells);
                continue;
            }
            r.validityJudge++;
            r.bump(row.get(1), row.get(2), V_JUDGE, 1);
            if (o.get(5).equals("1") && row.get(5).equals("0")) {
                r.toInvalid++;
            } else if (o.get(5).equals("0") && row.get(5).equals("1")) {
                r.toValid++;
            }
            if (!o.get(7).equals(row.get(7))) {
                r.caseChanges.merge(o.get(7) + "→" + row.get(7), 1L, Long::sum);
            }
            sink.row("validity", "판정 바뀜", cells);
        }
        for (List<String> o : old.values()) {
            r.validityOnlyOld++;
            r.bump(o.get(1), o.get(2), V_JUDGE, 1);
            sink.row("validity", "옛에만", o);
        }
    }

    // ------------------------------------------------------------------ summary

    private static void summary(Result r, Side a, Side b, Sink sink) throws IOException {
        Map<String, String> old = summaryLines(a);
        Map<String, String> fresh = summaryLines(b);
        for (Map.Entry<String, String> e : fresh.entrySet()) {
            String o = old.get(e.getKey());
            if (!Objects.equals(o, e.getValue())) {
                r.summary.add(new String[] {e.getKey(), o == null ? "없음" : o, e.getValue()});
            }
        }
        for (Map.Entry<String, String> e : old.entrySet()) {
            if (!fresh.containsKey(e.getKey())) {
                r.summary.add(new String[] {e.getKey(), e.getValue(), "없음"});
            }
        }
        for (String[] s : r.summary) {
            sink.row("summary", "다름", List.of(s));
        }
    }

    /** "이름…\t값" 줄: 마지막 칸이 값, 그 앞이 이름이다. 빈 줄과 # 줄은 건너뛴다. */
    private static Map<String, String> summaryLines(Side s) throws IOException {
        String text;
        try (Side.Opened o = s.open("summary_v1.txt")) {
            text = new String(o.readAll(), StandardCharsets.UTF_8);
            o.finish();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : text.split("\n", -1)) {
            String l = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (l.isEmpty() || l.startsWith("#")) {
                continue;
            }
            String[] f = l.split("\t", -1);
            if (f.length < 2) {
                out.put(l, "");
            } else {
                out.put(String.join(" ", java.util.Arrays.copyOf(f, f.length - 1)), f[f.length - 1]);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 작은 것들

    private static List<List<String>> all(Side s, String name, List<String> header) throws IOException {
        List<List<String>> out = new ArrayList<>();
        try (Side.Opened o = s.open(name)) {
            CsvRows in = o.rows();
            head(in, header, s, name);
            List<String> row;
            while ((row = in.next()) != null) {
                width(row, header, s, name);
                out.add(row);
            }
            o.finish();
        }
        return out;
    }

    private static long count(Side s, String name) throws IOException {
        long n = -1;
        try (Side.Opened o = s.open(name)) {
            CsvRows in = o.rows();
            while (in.next() != null) {
                n++;
            }
            o.finish();
        }
        return Math.max(n, 0);
    }

    private static void head(CsvRows in, List<String> header, Side s, String name) throws IOException {
        List<String> h = in.next();
        if (h == null || !h.equals(header)) {
            throw new Stop(s.label + " 판 " + s.id + "의 " + name + ": 머리줄이 다르다");
        }
    }

    private static void width(List<String> row, List<String> header, Side s, String name) {
        if (row.size() != header.size()) {
            throw new Stop(s.label + " 판 " + s.id + "의 " + name + ": 칸 수가 다른 줄이 있다");
        }
    }
}
