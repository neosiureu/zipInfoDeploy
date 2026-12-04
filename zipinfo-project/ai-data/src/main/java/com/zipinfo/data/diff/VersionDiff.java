package com.zipinfo.data.diff;

import com.zipinfo.data.FileOps;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.Cleaner;
import com.zipinfo.data.version.Root;
import com.zipinfo.data.version.RootLock;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * {@code diff --root <자료 뿌리> --old <판 ID> --new <판 ID>}(4단계 설계 a판 3절): 두 판을 댄다. 판 폴더는 읽기만 한다.
 * <ul>
 * <li>다 만든 판이면 원문(raw.zip)과 다섯 파일을, 멈춘 make의 .part면 원문만 댄다. 읽은 바이트로 version.txt의 해시를 댄다.</li>
 * <li>두 쪽이 다 만든 판이면 f판 4단계 가르기도 한다({@link Plan4}, 4-2 설계 a판 2절).</li>
 * <li>화면에는 수, 칸 이름, API 이름, 달, 판정 갈래만 낸다. 지역 코드·이름·주소·값은 내지 않는다.</li>
 * <li>값까지 든 자세한 것은 {@code <자료 뿌리>/diffs/<옛 ID>_<새 ID>/}에 쓴다(판 밖, 보내지 않는다). 다시 치면 새로 쓴다.</li>
 * <li>자료 뿌리 잠금(make.lock) 안에서 돈다: 보관 정리가 읽는 판을 줄이거나 지우지 않게.</li>
 * </ul>
 */
public final class VersionDiff {
    private static final int TOP_TAGS = 20;

    private VersionDiff() {}

    public static int run(Root root, String oldId, String newId, PrintStream out) throws IOException {
        for (String id : List.of(oldId, newId)) {
            if (!Root.ID.matcher(id).matches()) {
                throw new Stop("판 ID 꼴이 아니다: " + id);
            }
        }
        try (RootLock lock = RootLock.take(root.dir)) {
            Side a = Side.of(root, oldId, "옛");
            Side b = Side.of(root, newId, "새");
            out.println("대 보기(읽기만): 옛 판 " + oldId + " → 새 판 " + newId);
            out.println("- 옛 판: " + a.describe());
            out.println("- 새 판: " + b.describe());
            Path detail = root.dir.resolve("diffs").resolve(oldId + "_" + newId);
            Path part = detail.resolveSibling(detail.getFileName() + ".part");
            FileOps.deleteTree(part);
            Files.createDirectories(part);
            RawDiff.Result raw;
            FileDiff.Result files = null;
            Plan4.Result plan = null;
            int written;
            try (Details d = new Details(part)) {
                boolean both = a.complete && b.complete;
                raw = RawDiff.compare(a.raw, b.raw, d, out, both);
                if (both) {
                    files = FileDiff.compare(a, b, d);
                    plan = Plan4.run(a, b, raw, d);
                }
                written = d.files();
            } catch (IOException | RuntimeException e) {
                FileOps.cleanupAfter(part, e);
                throw e;
            }
            FileOps.deleteTree(detail);
            FileOps.retry(() -> Files.move(part, detail, StandardCopyOption.ATOMIC_MOVE));
            print(out, raw, files);
            if (plan != null) {
                Plan4.print(out, plan, files);
            }
            out.println("자세한 것(값이 들어 있어 보내지 않는다): " + root.dir.relativize(detail).toString().replace('\\', '/')
                    + " 파일 " + written + "개");
            out.println("대 보기 끝");
            return 0;
        }
    }

    // ------------------------------------------------------------------ 화면

    static void print(PrintStream out, RawDiff.Result r, FileDiff.Result f) {
        out.println("[원문] 묶음: 옛 " + r.bundlesOld + ", 새 " + r.bundlesNew + ", 옛에만 " + r.bundlesOnlyOld + ", 새에만 "
                + r.bundlesOnlyNew + " | 모두 같음 " + r.bundlesSame + ", 바뀜 " + r.bundlesChanged + ", 비었다가 생김 "
                + r.bundlesAppeared + ", 있다가 빔 " + r.bundlesEmptied);
        RawDiff.Counts t = r.total;
        out.println("[원문] 항목: 옛 " + t.oldItems + ", 새 " + t.newItems + " | 같음 " + t.same + ", 바뀜 " + t.changed + ", 옛에만 "
                + t.onlyOld + ", 새에만 " + t.onlyNew);
        out.println("[원문] 바뀐 칸(항목 수, 많은 차례): " + topTags(r.changedTags));
        out.println("[원문] 바뀐 칸 API마다: " + tagsByApi(r));
        out.println("[원문] 칸 둘 짝짓기를 건너뛴 묶음: " + r.pairSkipped);
        out.println("[원문] 칸 이름: " + tagLine(r));
        if (f == null) {
            out.println("[다섯 파일] 한쪽이 멈춘 make의 .part라 원문만 댔다");
        } else {
            out.println("[다섯 파일] 해시: 두 판 모두 version.txt와 같다(읽은 바이트로 댐)");
            out.println("[다섯 파일] replay_trades(page·pos 뺀 줄): " + rows(f.trades));
            out.println("[다섯 파일] cancels: " + rows(f.cancels));
            out.println("[다섯 파일] replay_bundles: 옛 " + f.bundlesOld + ", 새 " + f.bundlesNew + " | 수가 바뀐 묶음 " + f.bundlesChanged
                    + "(items " + f.itemsChanged + ", kept " + f.keptChanged + ", dropped " + f.droppedChanged + ", unresolved "
                    + f.unresolvedChanged + "), 옛에만 " + f.bundlesOnlyOld + ", 새에만 " + f.bundlesOnlyNew);
            out.println("[다섯 파일] validity: 옛 " + f.validityOld + ", 새 " + f.validityNew + " | 같음 " + f.validitySame
                    + ", 건수만 바뀜 " + f.validityCountOnly + ", 판정 바뀜 " + f.validityJudge + "(1→0 " + f.toInvalid + ", 0→1 "
                    + f.toValid + "), 옛에만 " + f.validityOnlyOld + ", 새에만 " + f.validityOnlyNew);
            out.println("[다섯 파일] validity 갈래 바뀜: " + (f.caseChanges.isEmpty() ? "없음" : joinCounts(f.caseChanges)));
            out.println("[다섯 파일] summary에서 값이 다른 줄 " + f.summary.size() + "개");
            for (String[] s : f.summary) {
                out.println("  " + s[0] + ": " + shortHash(s[1]) + " → " + shortHash(s[2]));
            }
            out.println("[다섯 파일] 지번 검색 사본 줄: " + (f.jibunOld < 0 ? "판에 없음" : "옛 " + f.jibunOld + ", 새 " + f.jibunNew));
        }
        String head = "원문(옛 새 같음 바뀜 옛에만 새에만) | 거래(옛에만 새에만) | 해제(옛에만 새에만) | 다른 묶음 | 판정 바뀐 유효성 줄";
        out.println("[API마다] " + head);
        for (String api : apis(r, f)) {
            out.println(api + " " + tableRow(r.byApi.get(api), f == null ? null : f.byApi.get(api), f != null));
        }
        out.println("[달마다] " + head);
        Set<String> months = new TreeSet<>(r.byMonth.keySet());
        if (f != null) {
            months.addAll(f.byMonth.keySet());
        }
        for (String ym : months) {
            out.println(ym + " " + tableRow(r.byMonth.get(ym), f == null ? null : f.byMonth.get(ym), f != null));
        }
    }

    private static String rows(FileDiff.Rows x) {
        return "옛 " + x.oldRows + ", 새 " + x.newRows + " | 같음 " + x.same + ", 옛에만 " + x.onlyOld + ", 새에만 " + x.onlyNew;
    }

    private static String tableRow(RawDiff.Counts c, long[] g, boolean files) {
        RawDiff.Counts z = c == null ? new RawDiff.Counts() : c;
        String raw = z.oldItems + " " + z.newItems + " " + z.same + " " + z.changed + " " + z.onlyOld + " " + z.onlyNew;
        if (!files) {
            return raw + " | - - | - - | - | -";
        }
        long[] v = g == null ? new long[FileDiff.WIDTH] : g;
        return raw + " | " + v[FileDiff.T_OLD] + " " + v[FileDiff.T_NEW] + " | " + v[FileDiff.C_OLD] + " " + v[FileDiff.C_NEW]
                + " | " + v[FileDiff.B_DIFF] + " | " + v[FileDiff.V_JUDGE];
    }

    /** API 차례: 받는 차례(Cleaner.APIS), 그 밖은 이름 차례. */
    private static List<String> apis(RawDiff.Result r, FileDiff.Result f) {
        Set<String> all = new TreeSet<>(r.byApi.keySet());
        if (f != null) {
            all.addAll(f.byApi.keySet());
        }
        List<String> out = new ArrayList<>();
        for (String a : Cleaner.APIS) {
            if (all.remove(a)) {
                out.add(a);
            }
        }
        out.addAll(all);
        return out;
    }

    private static String topTags(Map<String, Long> m) {
        return topTags(m, TOP_TAGS);
    }

    /** API마다 바뀐 칸(많은 차례로 여덟까지). 받는 차례. */
    private static String tagsByApi(RawDiff.Result r) {
        List<String> parts = new ArrayList<>();
        Set<String> all = new TreeSet<>(r.changedTagsByApi.keySet());
        List<String> order = new ArrayList<>();
        for (String a : Cleaner.APIS) {
            if (all.remove(a)) {
                order.add(a);
            }
        }
        order.addAll(all);
        for (String api : order) {
            parts.add(api + "(" + topTags(r.changedTagsByApi.get(api), 8) + ")");
        }
        return parts.isEmpty() ? "없음" : String.join(" | ", parts);
    }

    /** 많은 차례로 limit개, 나머지는 "그 밖 n가지 m"으로. */
    static String topTags(Map<String, Long> m, int limit) {
        if (m.isEmpty()) {
            return "없음";
        }
        List<Map.Entry<String, Long>> e = new ArrayList<>(m.entrySet());
        e.sort((x, y) -> y.getValue().equals(x.getValue()) ? x.getKey().compareTo(y.getKey()) : Long.compare(y.getValue(), x.getValue()));
        StringBuilder b = new StringBuilder();
        long rest = 0;
        for (int i = 0; i < e.size(); i++) {
            if (i < limit) {
                b.append(i == 0 ? "" : ", ").append(e.get(i).getKey()).append(' ').append(e.get(i).getValue());
            } else {
                rest += e.get(i).getValue();
            }
        }
        if (e.size() > limit) {
            b.append(", 그 밖 ").append(e.size() - limit).append("가지 ").append(rest);
        }
        return b.toString();
    }

    /** API마다 칸 이름이 같으면 "같음(n개)", 다르면 한쪽에만 있는 칸 이름. */
    private static String tagLine(RawDiff.Result r) {
        Set<String> apis = new TreeSet<>(r.tagsOld.keySet());
        apis.addAll(r.tagsNew.keySet());
        List<String> parts = new ArrayList<>();
        List<String> order = new ArrayList<>();
        for (String a : Cleaner.APIS) {
            if (apis.remove(a)) {
                order.add(a);
            }
        }
        order.addAll(apis);
        for (String api : order) {
            Set<String> o = r.tagsOld.getOrDefault(api, Set.of());
            Set<String> n = r.tagsNew.getOrDefault(api, Set.of());
            if (o.equals(n)) {
                parts.add(api + " 같음(" + o.size() + "개)");
            } else {
                Set<String> onlyO = new TreeSet<>(o);
                onlyO.removeAll(n);
                Set<String> onlyN = new TreeSet<>(n);
                onlyN.removeAll(o);
                parts.add(api + " 옛에만 " + onlyO + " 새에만 " + onlyN);
            }
        }
        return String.join(", ", parts);
    }

    private static String joinCounts(Map<String, Long> m) {
        List<String> p = new ArrayList<>();
        m.forEach((k, v) -> p.add(k + " " + v));
        return String.join(", ", p);
    }

    /** summary의 해시 값(16진 64자)은 앞 12자만. */
    private static String shortHash(String v) {
        return v.matches("[0-9A-Fa-f]{64}") ? v.substring(0, 12) + "…" : v;
    }

    // ------------------------------------------------------------------ 자세한 것(판 밖 파일)

    /** 값까지 든 줄을 파일마다 TSV로 쓴다. 파일은 처음 쓸 때 만든다. */
    static final class Details implements RawDiff.Sink, FileDiff.Sink, Closeable {
        private static final Map<String, String> HEADS = Map.of(
                "raw_bundles", "api\tcode\tym\told\tnew\tsame\tchanged\tonly_old\tonly_new",
                "raw_items", "kind\tapi\tcode\tym\ttags\told\tnew",
                "trades", "kind\tapi\tresp\tym\tday\tdeal\tcomplex_id\tcur10\tpath\tjibun\tname\tarea\tfloor\tbuild_year\tamount"
                        + "\tdeposit\tmonthly_rent\traw_umd",
                "cancels", "kind\t" + String.join("\t", Cleaner.CANCEL_HEADER),
                "bundles", "kind\tapi\tresp\tym\t(옛·새) items\tkept\tdropped\tunresolved",
                "validity", "kind\tarea\tapi\tym\tcode\t(옛·새) count\tvalid\tprescription\tcase",
                "summary", "kind\tname\told\tnew",
                "plan4", "side\tclass\tday_or_pair\traw\traw_tags\tbranch\tno_contract\tapi\tresp\tym\tpage\tpos\tday\tdeal"
                        + "\tcomplex_id\tcur10\tpath\tjibun\tname\tarea\tfloor\tbuild_year\tamount\tdeposit\tmonthly_rent\traw_umd");
        private final Path dir;
        private final Map<String, BufferedWriter> open = new LinkedHashMap<>();

        Details(Path dir) {
            this.dir = dir;
        }

        int files() {
            return open.size();
        }

        private BufferedWriter w(String file) throws IOException {
            BufferedWriter x = open.get(file);
            if (x == null) {
                x = Files.newBufferedWriter(dir.resolve(file + ".tsv"), StandardCharsets.UTF_8);
                open.put(file, x);
                x.write(HEADS.get(file));
                x.write('\n');
            }
            return x;
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
        }

        private static String item(Map<String, String> it) {
            if (it == null) {
                return "";
            }
            List<String> p = new ArrayList<>();
            it.forEach((k, v) -> p.add(k + "=" + v));
            return clean(String.join(" | ", p));
        }

        @Override
        public void bundle(String api, String code, String ym, RawDiff.Counts c) throws IOException {
            w("raw_bundles").write(String.join("\t", api, code, ym, String.valueOf(c.oldItems), String.valueOf(c.newItems),
                    String.valueOf(c.same), String.valueOf(c.changed), String.valueOf(c.onlyOld), String.valueOf(c.onlyNew)) + "\n");
        }

        @Override
        public void item(String kind, String api, String code, String ym, String tags, Map<String, String> oldItem,
                         Map<String, String> newItem) throws IOException {
            w("raw_items").write(String.join("\t", kind, api, code, ym, tags, item(oldItem), item(newItem)) + "\n");
        }

        @Override
        public void row(String file, String kind, List<String> cells) throws IOException {
            List<String> p = new ArrayList<>();
            p.add(kind);
            for (String c : cells) {
                p.add(clean(c));
            }
            w(file).write(String.join("\t", p) + "\n");
        }

        @Override
        public void close() throws IOException {
            IOException first = null;
            for (BufferedWriter x : open.values()) {
                try {
                    x.close();
                } catch (IOException e) {
                    if (first == null) {
                        first = e;
                    }
                }
            }
            if (first != null) {
                throw first;
            }
        }
    }
}
