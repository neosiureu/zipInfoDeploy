package com.zipinfo.data.diff;

import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.PyText;
import com.zipinfo.data.raw.RawBundles;
import com.zipinfo.data.raw.SnapshotZip;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 두 원문 zip을 묶음(API, 코드, 달)마다 댄다(4단계 설계 a판 3.2). 읽기만 한다.
 * <ul>
 * <li>항목은 칸 이름 → 받은 글(앞뒤 빈칸 그대로)이다. 칸 차례는 보지 않는다. 칸이 없는 것과 빈 글은 다르게 본다.</li>
 * <li>짝짓기는 묶음 안에서만 한다. (1) 똑같은 항목끼리(겹치면 그 수만큼) → 같음. (2) 남은 것 가운데 칸 하나만 다른 것끼리,
 *     (3) 그다음 칸 둘만 다른 것끼리 → 바뀜. (4) 그래도 남은 것 → 옛에만·새에만.
 *     옛 항목을 차례로 돌며, 맞는 새 항목 가운데 앞의 것을 고른다(돌릴 때마다 같은 결과).</li>
 * <li>(3)은 남은 옛·새 항목 수의 곱이 {@link #PAIR_LIMIT}보다 크면 건너뛰고 그 묶음 수를 센다(칸 꼴이 통째로 바뀐 묶음에서
 *     오래 걸리지 않게). 건너뛴 묶음의 남은 항목은 옛에만·새에만으로 센다.</li>
 * <li>화면용 수에는 코드를 넣지 않는다. 코드와 값은 {@link Sink}(판 밖 파일)로만 간다.</li>
 * <li>가르기(4-2 설계 a판 2.5)를 위해, 바라면 묶음마다 항목의 짝짓기 결과(갈래, 짝, 바뀐 칸, 해제 표시, 계약 칸 빔)를 남긴다.</li>
 * </ul>
 */
public final class RawDiff {
    public static final long PAIR_LIMIT = 4_000_000L;

    private RawDiff() {}

    /** 항목 수. */
    public static final class Counts {
        public long oldItems;
        public long newItems;
        public long same;
        public long changed;
        public long onlyOld;
        public long onlyNew;

        void add(Counts c) {
            oldItems += c.oldItems;
            newItems += c.newItems;
            same += c.same;
            changed += c.changed;
            onlyOld += c.onlyOld;
            onlyNew += c.onlyNew;
        }

        boolean differs() {
            return changed > 0 || onlyOld > 0 || onlyNew > 0;
        }
    }

    public static final class Result {
        public final Counts total = new Counts();
        public final Map<String, Counts> byApi = new TreeMap<>();
        public final Map<String, Counts> byMonth = new TreeMap<>();
        /** 바뀐 칸 이름들(+로 이음) → 그렇게 바뀐 항목 수. */
        public final Map<String, Long> changedTags = new TreeMap<>();
        /** API → (바뀐 칸 이름들 → 항목 수). */
        public final Map<String, Map<String, Long>> changedTagsByApi = new TreeMap<>();
        /** 묶음("api|code|ym") → 항목마다의 짝짓기 결과. keepItems일 때만 채운다. */
        public final Map<String, Items> items = new java.util.HashMap<>();
        public long bundlesOld;
        public long bundlesNew;
        public long bundlesOnlyOld;
        public long bundlesOnlyNew;
        public long bundlesSame;
        public long bundlesChanged;
        public long bundlesAppeared;
        public long bundlesEmptied;
        /** 칸 둘 짝짓기를 건너뛴 묶음 수. */
        public long pairSkipped;
        /** API마다 나온 칸 이름. */
        public final Map<String, Set<String>> tagsOld = new TreeMap<>();
        public final Map<String, Set<String>> tagsNew = new TreeMap<>();
    }

    /**
     * 묶음 하나의 항목마다 짝짓기 결과(가르기의 '그 밖' 갈래에 쓴다). 항목 차례는 쪽 차례로 이은 것이고, 쪽 안 차례(pos)는
     * 다듬기의 pos와 같다(0부터, 뺀 항목도 센다).
     */
    public static final class Items {
        public static final int SAME = 0;
        public static final int CHANGED = 1;
        public static final int ONLY = 2;
        public static final int KIND = 3;
        /** cdealType이 O(다듬기와 같은 읽기). */
        public static final int CANCELLED = 4;
        /** contractType과 contractTerm이 둘 다 비거나 없다. */
        public static final int NO_CONTRACT = 8;

        final String[][] pages = new String[2][];
        final int[][] starts = new int[2][];
        final byte[][] flags = new byte[2][];
        final int[][] partner = new int[2][];
        final String[][] tags = new String[2][];

        /** 쪽 번호와 쪽 안 차례로 항목 차례를 찾는다. 없으면 -1. side 0은 옛, 1은 새. */
        public int index(int side, String page, int pos) {
            String[] ps = pages[side];
            for (int k = 0; k < ps.length; k++) {
                if (ps[k].equals(page)) {
                    int end = k + 1 < ps.length ? starts[side][k + 1] : flags[side].length;
                    int at = starts[side][k] + pos;
                    return pos >= 0 && at < end ? at : -1;
                }
            }
            return -1;
        }

        public int kind(int side, int i) {
            return flags[side][i] & KIND;
        }

        public boolean has(int side, int i, int flag) {
            return (flags[side][i] & flag) != 0;
        }

        /** 짝의 차례(다른 쪽), 없으면 -1. */
        public int partner(int side, int i) {
            return partner[side][i];
        }

        /** 바뀐 칸 이름들(+로 이음). 바뀜이 아니면 null. */
        public String tags(int side, int i) {
            return tags[side] == null ? null : tags[side][i];
        }

        public int size(int side) {
            return flags[side].length;
        }
    }

    /** 자세한 것을 받는 곳(판 밖 파일). 화면에는 가지 않는다. */
    public interface Sink {
        void bundle(String api, String code, String ym, Counts c) throws IOException;

        /** kind: 바뀜·옛에만·새에만. 없는 쪽 항목은 null. */
        void item(String kind, String api, String code, String ym, String tags, Map<String, String> oldItem,
                  Map<String, String> newItem) throws IOException;
    }

    /** 묶음 하나의 짝짓기. pairs는 {옛 차례, 새 차례}. partnerA·partnerB는 짝(같음이나 바뀜)의 차례, 없으면 -1. */
    record Match(int same, List<int[]> pairs, List<Integer> onlyOld, List<Integer> onlyNew, boolean skipped, int[] partnerA,
                 int[] partnerB) {}

    public static Result compare(Path oldZip, Path newZip, Sink sink, PrintStream progress) throws IOException {
        return compare(oldZip, newZip, sink, progress, false);
    }

    /** keepItems면 묶음마다 항목의 짝짓기 결과를 {@link Result#items}에 남긴다. */
    public static Result compare(Path oldZip, Path newZip, Sink sink, PrintStream progress, boolean keepItems)
            throws IOException {
        Result r = new Result();
        Map<String, String> interned = new HashMap<>();
        try (SnapshotZip a = new SnapshotZip(oldZip); SnapshotZip b = new SnapshotZip(newZip)) {
            TreeMap<String, String[]> keys = new TreeMap<>();
            Set<String> inA = new HashSet<>();
            Set<String> inB = new HashSet<>();
            for (String[] k : a.bundles()) {
                keys.put(String.join("|", k), k);
                inA.add(String.join("|", k));
            }
            for (String[] k : b.bundles()) {
                keys.put(String.join("|", k), k);
                inB.add(String.join("|", k));
            }
            r.bundlesOld = inA.size();
            r.bundlesNew = inB.size();
            int n = 0;
            for (Map.Entry<String, String[]> e : keys.entrySet()) {
                String[] k = e.getValue();
                boolean hasA = inA.contains(e.getKey());
                boolean hasB = inB.contains(e.getKey());
                Loaded la = hasA ? items(a, k, "옛") : Loaded.EMPTY;
                Loaded lb = hasB ? items(b, k, "새") : Loaded.EMPTY;
                List<Map<String, String>> ia = la.items();
                List<Map<String, String>> ib = lb.items();
                tags(r.tagsOld, k[0], ia);
                tags(r.tagsNew, k[0], ib);
                Match m = match(ia, ib, PAIR_LIMIT);
                Counts c = new Counts();
                c.oldItems = ia.size();
                c.newItems = ib.size();
                c.same = m.same();
                c.changed = m.pairs().size();
                c.onlyOld = m.onlyOld().size();
                c.onlyNew = m.onlyNew().size();
                if (!hasA) {
                    r.bundlesOnlyNew++;
                } else if (!hasB) {
                    r.bundlesOnlyOld++;
                } else if (!c.differs()) {
                    r.bundlesSame++;
                } else if (c.oldItems == 0) {
                    r.bundlesAppeared++;
                } else if (c.newItems == 0) {
                    r.bundlesEmptied++;
                } else {
                    r.bundlesChanged++;
                }
                if (m.skipped()) {
                    r.pairSkipped++;
                }
                Items keep = keepItems ? new Items() : null;
                if (keep != null) {
                    fill(keep, 0, la, m.partnerA());
                    fill(keep, 1, lb, m.partnerB());
                }
                for (int[] p : m.pairs()) {
                    String t = interned.computeIfAbsent(String.join("+", changedTags(ia.get(p[0]), ib.get(p[1]))), x -> x);
                    r.changedTags.merge(t, 1L, Long::sum);
                    r.changedTagsByApi.computeIfAbsent(k[0], x -> new TreeMap<>()).merge(t, 1L, Long::sum);
                    sink.item("바뀜", k[0], k[1], k[2], t, ia.get(p[0]), ib.get(p[1]));
                    if (keep != null) {
                        mark(keep, 0, p[0], t);
                        mark(keep, 1, p[1], t);
                    }
                }
                if (keep != null) {
                    r.items.put(e.getKey(), keep);
                }
                for (int i : m.onlyOld()) {
                    sink.item("옛에만", k[0], k[1], k[2], "", ia.get(i), null);
                }
                for (int j : m.onlyNew()) {
                    sink.item("새에만", k[0], k[1], k[2], "", null, ib.get(j));
                }
                if (c.differs() || !hasA || !hasB) {
                    sink.bundle(k[0], k[1], k[2], c);
                }
                r.total.add(c);
                r.byApi.computeIfAbsent(k[0], x -> new Counts()).add(c);
                r.byMonth.computeIfAbsent(k[2], x -> new Counts()).add(c);
                n++;
                if (progress != null && (n % 1000 == 0 || n == keys.size())) {
                    progress.println("원문 묶음 " + n + "/" + keys.size() + " 댐");
                }
            }
        }
        return r;
    }

    /** 묶음의 항목(쪽 차례로 이음)과 쪽 번호, 그 쪽의 첫 항목 차례. */
    record Loaded(List<Map<String, String>> items, String[] pages, int[] starts) {
        static final Loaded EMPTY = new Loaded(List.of(), new String[0], new int[0]);
    }

    /** 묶음의 항목, 쪽 차례대로. 쪽을 읽지 못하면 코드 없이 멈춘다(SnapshotZip의 글에는 zip 안 경로가 든다). */
    private static Loaded items(SnapshotZip z, String[] k, String side) {
        List<Map<String, String>> out = new ArrayList<>();
        List<String> pages = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        try {
            for (RawBundles.Page p : z.pages(k[0], k[1], k[2])) {
                pages.add(p.number().toString());
                starts.add(out.size());
                out.addAll(p.items());
            }
        } catch (Stop e) {
            throw new Stop(side + " 판 원문의 쪽을 읽지 못했다(" + k[0] + ", " + k[2] + ")");
        }
        return new Loaded(out, pages.toArray(new String[0]), starts.stream().mapToInt(Integer::intValue).toArray());
    }

    /** 한쪽 항목의 갈래(같음·한쪽에만)와 짝, 해제 표시, 계약 칸 빔을 적는다. 바뀜은 {@link #mark}가 고친다. */
    private static void fill(Items it, int side, Loaded l, int[] partner) {
        int n = l.items().size();
        it.pages[side] = l.pages();
        it.starts[side] = l.starts();
        it.partner[side] = partner;
        byte[] f = new byte[n];
        for (int i = 0; i < n; i++) {
            Map<String, String> item = l.items().get(i);
            int v = partner[i] >= 0 ? Items.SAME : Items.ONLY;
            if (norm(item.get("cdealType")).equals("O")) {
                v |= Items.CANCELLED;
            }
            if (norm(item.get("contractType")).isEmpty() && norm(item.get("contractTerm")).isEmpty()) {
                v |= Items.NO_CONTRACT;
            }
            f[i] = (byte) v;
        }
        it.flags[side] = f;
    }

    private static void mark(Items it, int side, int i, String tags) {
        it.flags[side][i] = (byte) ((it.flags[side][i] & ~Items.KIND) | Items.CHANGED);
        if (it.tags[side] == null) {
            it.tags[side] = new String[it.flags[side].length];
        }
        it.tags[side][i] = tags;
    }

    private static String norm(String v) {
        return v == null ? "" : PyText.norm(v);
    }

    private static void tags(Map<String, Set<String>> into, String api, List<Map<String, String>> items) {
        Set<String> s = into.computeIfAbsent(api, x -> new TreeSet<>());
        for (Map<String, String> it : items) {
            s.addAll(it.keySet());
        }
    }

    // ------------------------------------------------------------------ 짝짓기

    static Match match(List<Map<String, String>> a, List<Map<String, String>> b, long limit) {
        int n = a.size();
        int m = b.size();
        boolean[] doneA = new boolean[n];
        boolean[] usedB = new boolean[m];
        int[] partnerA = new int[n];
        int[] partnerB = new int[m];
        Arrays.fill(partnerA, -1);
        Arrays.fill(partnerB, -1);
        // (1) 똑같은 항목: 칸 차례를 무시한 글로 찾는다. 같은 글이 여럿이면 앞의 것부터 쓴다.
        Map<String, ArrayDeque<Integer>> byCanon = new HashMap<>();
        for (int j = 0; j < m; j++) {
            byCanon.computeIfAbsent(canon(b.get(j)), x -> new ArrayDeque<>()).add(j);
        }
        int same = 0;
        for (int i = 0; i < n; i++) {
            ArrayDeque<Integer> q = byCanon.get(canon(a.get(i)));
            if (q != null && !q.isEmpty()) {
                int j = q.poll();
                usedB[j] = true;
                doneA[i] = true;
                partnerA[i] = j;
                partnerB[j] = i;
                same++;
            }
        }
        List<int[]> pairs = new ArrayList<>();
        // (2) 칸 하나만 다름: 칸 하나를 뺀 해시로 후보를 찾고, 칸을 하나하나 대 본다.
        List<Integer> leftA = left(doneA);
        List<Integer> leftB = left(usedB);
        if (!leftA.isEmpty() && !leftB.isEmpty()) {
            pairOne(a, b, leftA, leftB, doneA, usedB, pairs, partnerA, partnerB);
        }
        // (3) 칸 둘만 다름: 남은 것끼리 하나하나 댄다(곱이 limit 이하일 때만).
        leftA = left(doneA);
        leftB = left(usedB);
        boolean skipped = false;
        if (!leftA.isEmpty() && !leftB.isEmpty()) {
            if ((long) leftA.size() * leftB.size() > limit) {
                skipped = true;
            } else {
                for (int i : leftA) {
                    for (int j : leftB) {
                        if (!usedB[j] && differ(a.get(i), b.get(j), 2) <= 2) {
                            usedB[j] = true;
                            doneA[i] = true;
                            partnerA[i] = j;
                            partnerB[j] = i;
                            pairs.add(new int[] {i, j});
                            break;
                        }
                    }
                }
            }
        }
        return new Match(same, pairs, left(doneA), left(usedB), skipped, partnerA, partnerB);
    }

    private static void pairOne(List<Map<String, String>> a, List<Map<String, String>> b, List<Integer> leftA,
                                List<Integer> leftB, boolean[] doneA, boolean[] usedB, List<int[]> pairs, int[] partnerA,
                                int[] partnerB) {
        TreeSet<String> all = new TreeSet<>();
        for (int i : leftA) {
            all.addAll(a.get(i).keySet());
        }
        for (int j : leftB) {
            all.addAll(b.get(j).keySet());
        }
        List<String> tags = new ArrayList<>(all);
        Map<Long, List<Integer>> idx = new HashMap<>();
        for (int j : leftB) {
            long[] h = fieldHashes(b.get(j), tags);
            long sum = sum(h);
            Set<Long> seen = new HashSet<>();
            for (long x : h) {
                long key = sum - x;
                if (seen.add(key)) {
                    idx.computeIfAbsent(key, y -> new ArrayList<>()).add(j);
                }
            }
        }
        for (int i : leftA) {
            long[] h = fieldHashes(a.get(i), tags);
            long sum = sum(h);
            int best = -1;
            for (long x : h) {
                List<Integer> c = idx.get(sum - x);
                if (c == null) {
                    continue;
                }
                for (int j : c) {
                    if (best >= 0 && j >= best) {
                        break;
                    }
                    if (!usedB[j] && differ(a.get(i), b.get(j), 1) <= 1) {
                        best = j;
                        break;
                    }
                }
            }
            if (best >= 0) {
                usedB[best] = true;
                doneA[i] = true;
                partnerA[i] = best;
                partnerB[best] = i;
                pairs.add(new int[] {i, best});
            }
        }
    }

    private static List<Integer> left(boolean[] taken) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < taken.length; i++) {
            if (!taken[i]) {
                out.add(i);
            }
        }
        return out;
    }

    /** 칸 차례를 무시한 글: 이름 차례로 "이름\0글\1"을 잇는다(XML 글에는 \0·\1이 올 수 없다). */
    static String canon(Map<String, String> item) {
        List<String> names = new ArrayList<>(item.keySet());
        names.sort(null);
        StringBuilder s = new StringBuilder();
        for (String k : names) {
            s.append(k).append('\0').append(item.get(k)).append('\1');
        }
        return s.toString();
    }

    /** 다른 칸 수(한쪽에만 있는 칸도 다름). limit을 넘으면 거기서 센다. */
    static int differ(Map<String, String> x, Map<String, String> y, int limit) {
        int d = 0;
        for (Map.Entry<String, String> e : x.entrySet()) {
            if (!Objects.equals(e.getValue(), y.get(e.getKey()))) {
                if (++d > limit) {
                    return d;
                }
            }
        }
        for (String k : y.keySet()) {
            if (!x.containsKey(k)) {
                if (++d > limit) {
                    return d;
                }
            }
        }
        return d;
    }

    /** 다른 칸 이름, 이름 차례로. */
    static List<String> changedTags(Map<String, String> x, Map<String, String> y) {
        TreeSet<String> out = new TreeSet<>();
        for (Map.Entry<String, String> e : x.entrySet()) {
            if (!Objects.equals(e.getValue(), y.get(e.getKey()))) {
                out.add(e.getKey());
            }
        }
        for (String k : y.keySet()) {
            if (!x.containsKey(k)) {
                out.add(k);
            }
        }
        return new ArrayList<>(out);
    }

    /** 칸마다 (이름, 글)의 64비트 해시. 없는 칸은 0이다. 합에서 칸 하나를 빼면 "그 칸만 뺀 항목"의 열쇠가 된다. */
    private static long[] fieldHashes(Map<String, String> item, List<String> tags) {
        long[] h = new long[tags.size()];
        for (int t = 0; t < h.length; t++) {
            String v = item.get(tags.get(t));
            h[t] = v == null ? 0L : mix(h64(tags.get(t)) * 0x9E3779B97F4A7C15L + h64(v));
        }
        return h;
    }

    private static long sum(long[] h) {
        long s = 0;
        for (long x : h) {
            s += x;
        }
        return s;
    }

    /** FNV-1a 64를 UTF-16 글자마다 돌리고 섞는다(해시가 같아도 칸을 하나하나 대 보므로 겹침은 시간만 쓴다). */
    private static long h64(String s) {
        long x = 0xcbf29ce484222325L;
        for (int k = 0; k < s.length(); k++) {
            x ^= s.charAt(k);
            x *= 0x100000001b3L;
        }
        return mix(x);
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
