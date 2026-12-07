package com.zipinfo.data.clean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.History;
import com.zipinfo.ai.data.Window;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * 법정동 이력 대조(설계 b판 4.2). 모든 코드의 경로·창 안·현재 코드·앞 코드·뒤 코드, 시군구마다 후보와 윗 코드만 남음, 잇기 목록,
 * 그리고 시군구마다의 찾기 표(경로 → 현재 코드, 리 이름 → 경로)를 정한 꼴로 이은 글의 SHA-256을 파이썬 picker History·Cleaner로 세어 박았다.
 * 창 셋: 재생 창, 202301~202512, 202607~202712(뒤의 둘은 재생 창과 값이 달라 창을 따르는지 본다).
 */
class HistoryDigestTest {
    static final Path HISTORY = Path.of("../../experiment/frozen/codego/codego_history_v1.csv");

    record Want(Window w, String dump, int dumpLines, String index, int indexLines) {}

    static final List<Want> WANT = List.of(
            new Want(DataFiles.WINDOW_V1, "DF602567D92C512235A4A11E40826493B10817E94DCB8DA4F110582E4DCA0F04", 1456,
                    "1E9A3E05A847758BC315CC8004223F5A0F0C89C5B31E00AACCEBD162C6907AAD", 1648),
            new Want(new Window("202301", "202512", 3), "8C4405ABBA29CB87FDBFE6473638456EB020F903E2E0944F87AA6941AA0BABD1", 1456,
                    "543B4460FF593C3F69B0CFC106A55B422480FB785D466E88CF426DF5A679AE4F", 843),
            new Want(new Window("202607", "202712", 3), "47CB567AAA10034CCCF66E53B45BFB22F0C9034083F309F3F1B3E9640C6EF7A9", 1456,
                    "EB5986F3C03CD0CC94A2894D4E791839EC469197AA2CE66878D9F73F35824FBF", 844));

    @Test
    void historyAndIndexMatchPython() throws Exception {
        for (Want want : WANT) {
            CodegoHistory h = CodegoHistory.load(HISTORY, want.w());
            List<String> rows = new ArrayList<>(codes(h));
            List<String> out = new ArrayList<>();
            for (String c : rows) {
                String p = h.has(c) && !PyText.from(c, 5).equals("00000") ? h.path(c) : "-";
                out.add(String.join("\t", c, p, h.inWindow(c) ? "1" : "0", String.join(",", h.currentOf(c)),
                        String.join(",", h.beforeCodes(c)), String.join(",", h.nextCodes(c))));
            }
            Set<String> sggs = new TreeSet<>(PyText.CODE_POINTS);
            for (String c : rows) {
                sggs.add(PyText.slice(c, 0, 5));
            }
            for (String s : sggs) {
                out.add(String.join("\t", "cand", s, String.join(",", h.candidates(s)), h.sggUpperOnly(s) ? "1" : "0"));
            }
            out.add("links\t" + String.join(",", h.links()));
            assertEquals(want.dumpLines(), out.size(), want.w().toString());
            assertEquals(want.dump(), sha(out), "이력 " + want.w());

            Cleaner cl = new Cleaner(h);
            List<String> idx = new ArrayList<>();
            for (String s : sggs) {
                Cleaner.Index ix = cl.index(s);
                for (String p : sorted(ix.full().keySet())) {
                    idx.add(String.join("\t", "full", s, p, String.join(",", sorted(ix.full().get(p)))));
                }
                for (String n : sorted(ix.ri().keySet())) {
                    Map<String, Set<String>> m = ix.ri().get(n);
                    for (String p : sorted(m.keySet())) {
                        idx.add(String.join("\t", "ri", s, n, p, String.join(",", sorted(m.get(p)))));
                    }
                }
            }
            assertEquals(want.indexLines(), idx.size(), want.w().toString());
            assertEquals(want.index(), sha(idx), "찾기 표 " + want.w());
        }
    }

    /** ai-core의 도구용 이력(1-②)과 창 안 경로가 같은가: 창 안 법정동의 경로는 모두 hasDong이 참이고, 창 밖에만 있는 경로는 거짓이다. */
    @Test
    void aiCoreHistoryAgreesOnTheWindow() throws Exception {
        CodegoHistory h = CodegoHistory.load(HISTORY, DataFiles.WINDOW_V1);
        History tool = History.load(HISTORY, DataFiles.WINDOW_V1);
        Set<String> in = new TreeSet<>();
        for (String c : h.dongCodes(null)) {
            in.add(PyText.slice(c, 0, 5) + "|" + h.path(c));
            assertTrue(tool.hasDong(PyText.slice(c, 0, 5), h.path(c)), c);
        }
        int outside = 0;
        for (String c : codes(h)) {
            if (PyText.from(c, 5).equals("00000") || h.inWindow(c)) {
                continue;
            }
            String key = PyText.slice(c, 0, 5) + "|" + h.path(c);
            if (!in.contains(key)) {
                outside++;
                assertEquals(false, tool.hasDong(PyText.slice(c, 0, 5), h.path(c)), c);
            }
        }
        assertTrue(outside > 0, "창 밖에만 있는 경로가 하나는 있어야 이 시험이 뜻이 있다");
    }

    static List<String> codes(CodegoHistory h) throws Exception {
        List<String> out = new ArrayList<>();
        for (List<String> r : PyCsv.readAll(HISTORY).subList(1, PyCsv.readAll(HISTORY).size())) {
            out.add(r.get(0));
        }
        return sorted(new TreeSet<>(out));
    }

    static List<String> sorted(java.util.Collection<String> xs) {
        List<String> out = new ArrayList<>(xs);
        out.sort(PyText.CODE_POINTS);
        return out;
    }

    static String sha(List<String> lines) throws Exception {
        StringBuilder b = new StringBuilder();
        for (String l : lines) {
            b.append(l).append('\n');
        }
        return HexFormat.of().withUpperCase()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(b.toString().getBytes(StandardCharsets.UTF_8)));
    }
}
