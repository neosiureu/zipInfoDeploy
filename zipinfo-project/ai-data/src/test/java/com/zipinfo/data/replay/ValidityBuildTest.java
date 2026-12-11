package com.zipinfo.data.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.Cleaner;
import com.zipinfo.data.clean.CodegoHistory;
import com.zipinfo.data.clean.PyCsv;
import com.zipinfo.data.clean.PyText;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 멈춤 칸 목록(7-0 설계 d판 1절, 시험 S2): 건이 있는 후보가 둘 이상인 칸을 처음에 던지지 않고 다 모은 뒤 멈춘다.
 * 실패 글에 코드가 찍히지 않게 칸 값은 같음만 댄다.
 */
class ValidityBuildTest {
    static final Path REAL_HISTORY = Path.of("../../experiment/frozen/codego/codego_history_v1.csv");

    /** 얼린 이력 표에서 후보가 둘 이상인 첫 시군구. */
    static String twoCandidateArea(CodegoHistory hist) throws Exception {
        List<List<String>> rows = PyCsv.readAll(REAL_HISTORY);
        for (List<String> r : rows.subList(1, rows.size())) {
            String sgg = r.get(0).substring(0, 5);
            if (hist.candidates(sgg).size() >= 2) {
                return sgg;
            }
        }
        return null;
    }

    @Test
    void everyMultiSourceCellIsCollectedBeforeTheStop() throws Exception {
        CodegoHistory hist = CodegoHistory.load(REAL_HISTORY, DataFiles.WINDOW_V1);
        String area = twoCandidateArea(hist);
        assertNotNull(area, "후보가 둘 이상인 시군구가 얼린 표에 있다");
        List<String> c = hist.candidates(area);
        List<String> apis = PyText.codeSorted(Cleaner.APIS);
        List<String> months = List.of("202401", "202402", "202403");
        ValidityBuild v = new ValidityBuild();
        // 칸 1: 첫 API 202401에 두 후보 모두 건(2·1)
        v.count(area, apis.get(0), "202401", c.get(0));
        v.count(area, apis.get(0), "202401", c.get(0));
        v.count(area, apis.get(0), "202401", c.get(1));
        // one 칸(멈추지 않음): 첫 API 202402에 한 후보만
        v.count(area, apis.get(0), "202402", c.get(1));
        // 칸 2: 둘째 API 202403에 두 후보 모두 건(1·1)
        v.count(area, apis.get(1), "202403", c.get(0));
        v.count(area, apis.get(1), "202403", c.get(1));
        Stop s = assertThrows(Stop.class, () -> v.rows(hist, List.of(area), months));
        assertEquals("건이 있는 후보가 둘 이상인 달이 있다", s.getMessage(), "멈춤 글은 그대로");
        assertEquals(Stop.MULTI_SOURCE, s.kind());
        assertEquals(2, s.cellCount(), "처음 칸에서 던지지 않고 둘 다 남긴다");
        assertEquals(2 * c.size(), s.cells().size(), "칸마다 후보 수만큼 줄");
        List<List<String>> want = new ArrayList<>();
        for (String[] cell : new String[][] {{apis.get(0), "202401"}, {apis.get(1), "202403"}}) {
            for (int i = 0; i < c.size(); i++) {
                int n = cell[1].equals("202401") ? (i == 0 ? 2 : i == 1 ? 1 : 0) : (i <= 1 ? 1 : 0);
                want.add(List.of(area, cell[0], cell[1], c.get(i), String.valueOf(n)));
            }
        }
        assertTrue(want.equals(s.cells()), "칸 줄(영역·API·달·후보·건수)이 차례대로 맞다");
        // 둘 다 없으면 멈추지 않고, one 칸의 줄은 지금과 같다
        ValidityBuild ok = new ValidityBuild();
        ok.count(area, apis.get(0), "202402", c.get(1));
        List<List<Object>> rows = ok.rows(hist, List.of(area), months);
        assertEquals(apis.size() * months.size() * c.size(), rows.size());
        long oneRows = rows.stream().filter(r -> r.get(7).equals("one")).count();
        assertEquals(c.size(), oneRows);
        assertTrue(rows.stream().filter(r -> r.get(7).equals("one") && r.get(3).equals(c.get(1)))
                .allMatch(r -> r.get(5).equals(1) && r.get(6).equals("") && r.get(4).equals(1)));
    }
}
