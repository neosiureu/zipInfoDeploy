package com.zipinfo.service.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.harness.Fingerprint;
import com.zipinfo.service.BadRequest;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Prints;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 시험 A4(7-1 설계 g판 4.4·7절): 질문 고르기. 틀 파일 해시, 고른 틀의 범위, 쏠림 셈(찍기만 한다).
 * 틀 글과 질문 글은 찍지 않는다.
 */
class QuestionsTest {

    @Test
    void templateFileHash() throws Exception {
        assertEquals(Questions.SHA256, Prints.file(Frozen.TEMPLATES), "틀 파일이 templates_v0.json과 같다(줄 끝 LF로 맞춘 지문)");
        assertEquals(Fingerprint.file(Frozen.TEMPLATES), Prints.file(Frozen.TEMPLATES), "지문 셈이 하네스와 같다");
        Questions q = Questions.load(Frozen.TEMPLATES);
        for (String t : Questions.TYPES) {
            assertEquals(5, q.size(t));
        }
        assertEquals(List.of(2), q.candidates("T3", 1));
        assertEquals(2, q.candidates("T3", 3).size());
        assertEquals(2, q.candidates("T3", 6).size());
    }

    /** 사용자 PC는 이 파일을 CRLF로 꺼낸다(autocrlf). 그래도 읽히고 같은 질문을 고른다. */
    @Test
    void crlfCopyLoadsTheSame(@TempDir Path tmp) throws Exception {
        String lf = Files.readString(Frozen.TEMPLATES, StandardCharsets.UTF_8);
        assertTrue(lf.indexOf('\r') < 0 && lf.indexOf('\n') >= 0);
        Path crlf = tmp.resolve("templates_v0.json");
        Files.writeString(crlf, lf.replace("\n", "\r\n"), StandardCharsets.UTF_8);
        Questions a = Questions.load(Frozen.TEMPLATES);
        Questions b = Questions.load(crlf);
        for (int i = 1; i <= 30; i++) {
            String cid = "apt|99999|가나동|0|" + i + "|0";
            assertTrue(a.pick(cid, "월세", "T4", null, "가").equals(b.pick(cid, "월세", "T4", null, "가")), "같은 질문(글은 찍지 않는다)");
            assertTrue(a.pick(cid, "매매", "T3", 3, "가").equals(b.pick(cid, "매매", "T3", 3, "가")), "같은 질문(글은 찍지 않는다)");
        }
    }

    @Test
    void changedFileDoesNotLoad(@TempDir Path tmp) throws Exception {
        byte[] b = Files.readAllBytes(Frozen.TEMPLATES);
        b[b.length - 2] = (byte) (b[b.length - 2] == ' ' ? '\t' : ' ');
        Path f = tmp.resolve("templates_v0.json");
        Files.write(f, b);
        assertThrows(IOException.class, () -> Questions.load(f));
    }

    @Test
    void picksWithinRangeForAllListings() throws Exception {
        Questions q = Questions.load(Frozen.TEMPLATES);
        Map<String, Map<Integer, Integer>> counts = new TreeMap<>();
        int picks = 0;
        for (Map<String, String> r : Frozen.listings()) {
            String cid = r.get("complex_id");
            String deal = r.get("deal");
            String name = Names.clean(r.get("stockName"));
            List<String> types = deal.equals("월세") ? List.of("T1", "T2", "T3", "T4") : List.of("T1", "T2", "T3", "T5");
            for (String t : types) {
                for (Integer m : t.equals("T3") ? List.of(1, 3, 6) : java.util.Arrays.asList((Integer) null)) {
                    Questions.Question a = q.pick(cid, deal, t, m, name);
                    assertTrue(a.equals(q.pick(cid, deal, t, m, name)), "같은 매물은 늘 같은 문장(글은 찍지 않는다)");
                    int period = m == null ? 12 : m;
                    assertEquals(period, a.months());
                    assertTrue(q.candidates(t, period).contains(a.index()), "고른 틀이 그 유형·달 수의 후보 안");
                    if (t.equals("T3")) {
                        assertEquals(period, Questions.periodOf(a.text()), "T3 질문 글의 기간 말이 그 달 수");
                    }
                    assertTrue(Normalizer.isNormalized(a.text(), Normalizer.Form.NFC) && a.text().indexOf('{') < 0
                            && a.text().indexOf('}') < 0);
                    counts.computeIfAbsent(t + (m == null ? "" : "-" + m + "달"), k -> new TreeMap<>()).merge(a.index(), 1, Integer::sum);
                    picks++;
                }
            }
        }
        System.out.println("A4 고른 틀 자리별 수(유형·달 수 → 틀 자리=수, 매물 75개): " + counts + ", 모두 " + picks);
    }

    @Test
    void nameGoesIntoSlot() throws Exception {
        Questions q = Questions.load(Frozen.TEMPLATES);
        // T2 틀은 다섯 모두 이름 칸이 있다(틀 25개 가운데 16개에 있다).
        for (int i = 1; i <= 20; i++) {
            Questions.Question a = q.pick("apt|99999|가나동|0|" + i + "|0", "매매", "T2", null, "가나 Ⅱ단지");
            assertTrue(a.text().contains("가나 Ⅱ단지"), "이름 칸에 다듬은 이름이 들어간다");
        }
    }

    @Test
    void hashPickMatchesIndependentCount() throws Exception {
        // 파이썬으로 따로 센 값: int.from_bytes(sha256(열쇠).digest()[:8], 'big') % 후보 수. 앞 8바이트가 2^63 이상인 열쇠라 부호를 잘못 다루면 다르다.
        Questions q = Questions.load(Frozen.TEMPLATES);
        assertEquals(3, q.pick("apt|99999|가나동|0|3|0", "매매", "T1", null, "가").index());
        assertEquals(4, q.pick("apt|99999|가나동|0|8|0", "월세", "T1", null, "가").index());
        assertEquals(3, q.pick("apt|99999|가나동|0|1|0", "전세", "T3", 6, "가").index());
        assertEquals(4, q.pick("apt|99999|가나동|0|4|0", "월세", "T3", 3, "가").index());
    }

    @Test
    void badRequests() throws Exception {
        Questions q = Questions.load(Frozen.TEMPLATES);
        String cid = "apt|99999|가나동|0|1|0";
        assertThrows(BadRequest.class, () -> q.pick(cid, "월세", "T5", null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "T4", null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "전세", "T4", null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "T6", null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", null, null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "t1", null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "T3", null, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "T3", 2, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "T3", 12, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "매매", "T1", 3, "가"));
        assertThrows(BadRequest.class, () -> q.pick(cid, "월세", "T4", 12, "가"));
    }
}
