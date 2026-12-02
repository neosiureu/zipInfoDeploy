package com.zipinfo.data.replay;

import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.data.clean.Cleaner;
import com.zipinfo.data.clean.CodegoHistory;
import com.zipinfo.data.clean.JibunLookup;
import com.zipinfo.data.clean.Pendings;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.clean.PyText;
import com.zipinfo.data.raw.RawBundles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 원문 묶음을 파이썬 prep replay.build와 같은 차례로 돌며 다듬어, 다섯 파일을 흘려 쓴다(설계 b판 2.2·2.4·2.5).
 * 차례: API(코드 값 차례) × 코드 × 달 × 쪽(번호 차례) × 쪽 안 차례. 거래를 다 올려 두지 않는다.
 */
public final class ReplayBuild {
    public static final List<String> OUT_FILES = List.of("replay_trades_v1.csv", "replay_bundles_v1.csv",
            "validity_v1.csv", "cancels_v1.csv", "summary_v1.txt");
    /** 셈 파일에 적는 도로명주소 갈래 이름(Pending.why → 셈 파일 이름). 땅 이름을 넣지 않는다. */
    static final Map<String, String> WHY_LABEL = Map.of(Cleaner.WHY_RI, "리 겹침", Cleaner.WHY_SPLIT, "갈라진 동");

    /** 셈. reasons는 뺀 까닭마다, pend는 "갈래|정함" 꼴, cancelSkip은 열쇠를 못 만든 까닭마다. */
    public static final class Counts {
        public long bundles;
        public long pages;
        public long items;
        public long kept;
        public long dropped;
        public long unresolved;
        public long cancels;
        public long validityRows;
        public final Map<String, Long> reasons = new TreeMap<>(PyText.CODE_POINTS);
        public final Map<String, Long> pend = new HashMap<>();
        public final Map<String, Long> cancelSkip = new HashMap<>();
    }

    private ReplayBuild() {}

    /** dir(없는 새 폴더여야 한다. 위 폴더는 없으면 만든다)에 재생 파일 셋과 해제 줄 파일을 쓰고 셈을 낸다. 셈 파일은 summary가 짓는다. */
    public static Counts run(RawBundles raw, CodegoHistory hist, List<String> codes, List<String> months,
                             JibunLookup juso, List<String> areas, Path dir) throws IOException {
        Path parent = dir.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.createDirectory(dir);
        Counts c = new Counts();
        Cleaner cl = new Cleaner(hist);
        Pendings pendings = new Pendings(hist, juso, cl);
        ValidityBuild vb = new ValidityBuild();
        try (PyCsv trades = PyCsv.create(dir.resolve(OUT_FILES.get(0)));
             PyCsv bundles = PyCsv.create(dir.resolve(OUT_FILES.get(1)));
             PyCsv cancels = PyCsv.create(dir.resolve(OUT_FILES.get(3)))) {
            trades.row(TradeStore.TRADE_HEADER);
            bundles.row(TradeStore.BUNDLE_HEADER);
            cancels.row(Cleaner.CANCEL_HEADER);
            for (String api : PyText.codeSorted(Cleaner.APIS)) {
                for (String code : codes) {
                    for (String ym : months) {
                        long items = 0;
                        long kept = 0;
                        long dropped = 0;
                        long unresolved = 0;
                        c.bundles++;
                        c.pages += raw.pageCount(api, code, ym);
                        for (RawBundles.Page page : raw.pages(api, code, ym)) {
                            int pos = 0;
                            for (Map<String, String> item : page.items()) {
                                items++;
                                int p = pos++;
                                Cleaner.Result res = cl.clean(api, code, ym, page.number(), item);
                                if (res instanceof Cleaner.Dropped d) {
                                    dropped++;
                                    c.reasons.merge(d.reason(), 1L, Long::sum);
                                    if (d.reason().equals(Cleaner.CANCEL)) {
                                        Cleaner.CancelLine line = Cleaner.cancel(api, code, ym, item);
                                        if (line.row() == null) {
                                            c.cancelSkip.merge(line.skip(), 1L, Long::sum);
                                        } else {
                                            cancels.row(line.row());
                                            c.cancels++;
                                        }
                                    }
                                    continue;
                                }
                                Cleaner.Kept k;
                                if (res instanceof Cleaner.Pending pd) {
                                    k = pendings.resolve(pd);
                                    c.pend.merge(WHY_LABEL.get(pd.why()) + "|" + (k != null ? "정함" : "못 정함"), 1L, Long::sum);
                                    if (k == null) {
                                        unresolved++;
                                        continue;
                                    }
                                } else {
                                    k = (Cleaner.Kept) res;
                                }
                                kept++;
                                trades.row(Cleaner.tradeRow(k, Cleaner.fields(item), p));
                                vb.count(k.sgg(), api, ym, code);
                            }
                        }
                        bundles.row(List.of(api, code, ym, items, kept, dropped, unresolved));
                        c.items += items;
                        c.kept += kept;
                        c.dropped += dropped;
                        c.unresolved += unresolved;
                    }
                }
            }
        }
        List<List<Object>> rows = vb.rows(hist, areas, months);
        try (PyCsv v = PyCsv.create(dir.resolve(OUT_FILES.get(2)))) {
            v.row(ValidityTable.HEADER);
            for (List<Object> r : rows) {
                v.row(r);
            }
        }
        c.validityRows = rows.size();
        return c;
    }

    /** 셈 파일의 글(파이썬 clean_ref build.summary_text와 같은 꼴). inputs는 (이름, 해시) 차례. */
    public static String summary(List<String[]> inputs, String first, String last, Counts c) {
        StringBuilder b = new StringBuilder("# 실제 자료 층 2단계 다듬기 셈(파이썬 clean_ref와 자바 ai-data가 같은 꼴로 쓴다)\n");
        for (String[] in : inputs) {
            b.append("입력\t").append(in[0]).append('\t').append(in[1]).append('\n');
        }
        b.append("창\t").append(first).append('~').append(last).append('\n');
        b.append("묶음\t").append(c.bundles).append('\n');
        b.append("쪽\t").append(c.pages).append('\n');
        b.append("받은 거래\t").append(c.items).append('\n');
        b.append("남긴 거래\t").append(c.kept).append('\n');
        b.append("뺀 거래\t").append(c.dropped).append('\n');
        b.append("못 정한 거래\t").append(c.unresolved).append('\n');
        for (Map.Entry<String, Long> e : c.reasons.entrySet()) {
            b.append("뺀 까닭\t").append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        for (String why : List.of("리 겹침", "갈라진 동")) {
            for (String st : List.of("정함", "못 정함")) {
                b.append("도로명주소\t").append(why).append('\t').append(st).append('\t')
                        .append(c.pend.getOrDefault(why + "|" + st, 0L)).append('\n');
            }
        }
        b.append("해제 줄\t파일\t").append(c.cancels).append('\n');
        for (String why : List.of("지번을 못 읽음", "landCd 값을 모름")) {
            b.append("해제 줄\t").append(why).append('\t').append(c.cancelSkip.getOrDefault(why, 0L)).append('\n');
        }
        b.append("유효성 줄\t").append(c.validityRows).append('\n');
        return b.toString();
    }

    public static void writeSummary(Path file, String text) throws IOException {
        Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    /** 다섯 파일의 "SHA-256  이름  바이트" 줄. */
    public static List<String> hashLines(Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        for (String n : OUT_FILES) {
            Path p = dir.resolve(n);
            out.add(sha256(p) + "  " + n + "  " + Files.size(p));
        }
        return out;
    }

    public static String sha256(Path p) throws IOException {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            try (var in = Files.newInputStream(p)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            }
            return java.util.HexFormat.of().withUpperCase().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
