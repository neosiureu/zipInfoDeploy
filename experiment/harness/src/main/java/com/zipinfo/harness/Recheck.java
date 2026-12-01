package com.zipinfo.harness;

import com.fasterxml.jackson.databind.JsonNode;
import com.zipinfo.ai.report.Checker;
import com.zipinfo.ai.report.Finding;
import com.zipinfo.ai.report.Report;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 실제 답 대조(순서 12, recheck)의 하네스 쪽. 한 단계 기록 폴더 바로 아래의 기록(*.jsonl) 모두에서 모든 제출 사건(받아들인 것과 막힌 것)에
 * 검사기 v3의 세 코드(Checker.reportCodes, ④가 쓰는 것과 같은 메서드)를 건다. 다른 검사와 도구 결과는 쓰지 않는다.
 * <ul>
 * <li>요청을 보내지 않는다. plan.txt와 기록은 고치지 않는다(새 코드의 plan은 옛 단계의 plan.txt를 새 요청 지문으로 다시 써 버린다).</li>
 * <li>쓰는 것: 기록 폴더의 recheck/java.tsv. 줄마다 실행 ID, 제출 차례(1부터), 세 코드의 1·0, 받아들여진 제출인지(accepted 앞의 마지막 제출, 채점
 *     accepted_submission과 같은 셈)다. 글은 쓰지 않는다. 파이썬 prep recheck가 같은 기록에 score.report_codes를 걸어 제출마다 댄다.</li>
 * <li>화면에는 수만 낸다.</li>
 * </ul>
 */
final class Recheck {
    static final List<String> CODES = List.of("FORBIDDEN", "LITERAL_DIRECTION", "SOURCE");
    static final String HEAD = "실행\t제출\tFORBIDDEN\tLITERAL_DIRECTION\tSOURCE\t받아들임";
    static final String OUT = "recheck/java.tsv";

    private Recheck() {}

    static int run(Path dir, PrintStream out) throws IOException {
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("기록 폴더가 없다: " + dir);
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jsonl"))
                    .sorted((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString())).toList();
        }
        StringBuilder tsv = new StringBuilder(HEAD).append('\n');
        int records = 0;
        int submits = 0;
        int accepted = 0;
        int[] any = new int[CODES.size()];
        int[] fin = new int[CODES.size()];
        for (Path p : files) {
            RunFile f = RunFile.read(p, false);
            if (f.header() == null) {
                continue;
            }
            records++;
            String id = f.header().path("run_id").asText();
            List<int[]> rows = new ArrayList<>();
            int last = -1;
            for (JsonNode e : f.events()) {
                String type = e.path("type").asText();
                if (type.equals("submit")) {
                    Set<String> got;
                    try {
                        got = Checker.reportCodes(Report.parse(e.get("input"))).stream().map(Finding::code).collect(Collectors.toSet());
                    } catch (IllegalArgumentException x) {
                        throw new IllegalArgumentException(id + "의 " + (rows.size() + 1) + "번째 제출을 읽지 못했다: " + x.getMessage(), x);
                    }
                    int[] r = new int[CODES.size() + 1];
                    for (int i = 0; i < CODES.size(); i++) {
                        r[i] = got.contains(CODES.get(i)) ? 1 : 0;
                    }
                    rows.add(r);
                    last = rows.size() - 1;
                } else if (type.equals("accepted") && last >= 0) {
                    rows.get(last)[CODES.size()] = 1;
                }
            }
            for (int k = 0; k < rows.size(); k++) {
                int[] r = rows.get(k);
                tsv.append(id).append('\t').append(k + 1);
                for (int x : r) {
                    tsv.append('\t').append(x);
                }
                tsv.append('\n');
                submits++;
                accepted += r[CODES.size()];
                for (int i = 0; i < CODES.size(); i++) {
                    any[i] += r[i];
                    fin[i] += r[i] * r[CODES.size()];
                }
            }
        }
        Path to = dir.resolve(OUT);
        Files.createDirectories(to.getParent());
        Files.writeString(to, tsv.toString(), StandardCharsets.UTF_8);
        out.println("recheck(검사기 v3 세 코드): 기록 " + records + "개, 제출 " + submits + "개(받아들인 것 " + accepted + "개). 코드가 난 제출 "
                + counts(any) + ", 받아들인 제출 " + counts(fin));
        out.println(dir.getFileName() + "/" + OUT + "를 썼다. prep recheck로 파이썬과 댄다");
        return 0;
    }

    static String counts(int[] n) {
        List<String> s = new ArrayList<>();
        for (int i = 0; i < CODES.size(); i++) {
            s.add(CODES.get(i) + " " + n[i]);
        }
        return String.join(" · ", s);
    }
}
