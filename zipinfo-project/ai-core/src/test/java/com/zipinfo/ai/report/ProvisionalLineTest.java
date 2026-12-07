package com.zipinfo.ai.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Window;
import org.junit.jupiter.api.Test;

/**
 * 실제 자료 층 1-②: PROVISIONAL 처방 글(④가 막으면 모델에 간다)을 창 값으로 짓는다.
 * 재생 창이면 8820241의 글과 글자까지 같다. 조사는 숫자 끝자리의 읽는 소리(영·일·이·삼·사·오·육·칠·팔·구)로 고른다.
 */
class ProvisionalLineTest {
    @Test
    void theReplayWindowGivesTheOldLines() {
        assertEquals("기간에 202609나 202610이 들면 잠정이다", Checker.provisionalLine(true, DataFiles.WINDOW_V1));
        assertEquals("기간에 202609·202610이 없으면 잠정이 아니다", Checker.provisionalLine(false, DataFiles.WINDOW_V1));
    }

    @Test
    void particlesFollowHowTheLastDigitIsRead() {
        String[][] want = {
            {"202601", "기간에 202512나 202601이 들면 잠정이다", "기간에 202512·202601이 없으면 잠정이 아니다"},
            {"202602", "기간에 202601이나 202602가 들면 잠정이다", "기간에 202601·202602가 없으면 잠정이 아니다"},
            {"202603", "기간에 202602나 202603이 들면 잠정이다", "기간에 202602·202603이 없으면 잠정이 아니다"},
            {"202604", "기간에 202603이나 202604가 들면 잠정이다", "기간에 202603·202604가 없으면 잠정이 아니다"},
            {"202605", "기간에 202604나 202605가 들면 잠정이다", "기간에 202604·202605가 없으면 잠정이 아니다"},
            {"202606", "기간에 202605나 202606이 들면 잠정이다", "기간에 202605·202606이 없으면 잠정이 아니다"},
            {"202607", "기간에 202606이나 202607이 들면 잠정이다", "기간에 202606·202607이 없으면 잠정이 아니다"},
            {"202608", "기간에 202607이나 202608이 들면 잠정이다", "기간에 202607·202608이 없으면 잠정이 아니다"},
            {"202609", "기간에 202608이나 202609가 들면 잠정이다", "기간에 202608·202609가 없으면 잠정이 아니다"},
            {"202610", "기간에 202609나 202610이 들면 잠정이다", "기간에 202609·202610이 없으면 잠정이 아니다"},
            {"202611", "기간에 202610이나 202611이 들면 잠정이다", "기간에 202610·202611이 없으면 잠정이 아니다"},
            {"202612", "기간에 202611이나 202612가 들면 잠정이다", "기간에 202611·202612가 없으면 잠정이 아니다"},
        };
        for (String[] x : want) {
            Window w = new Window("202501", x[0], 2);
            assertEquals(x[1], Checker.provisionalLine(true, w));
            assertEquals(x[2], Checker.provisionalLine(false, w));
        }
    }

    /** 자바 묶음: 세 달이면 가운데 달까지 모두 적는다. 두 달 글은 그 꼴의 한 경우다. 한 달도 받는다. */
    @Test
    void everyProvisionalMonthIsWritten() {
        Window v2 = new Window("202312", "202611", 3);
        assertEquals("기간에 202609나 202610이나 202611이 들면 잠정이다", Checker.provisionalLine(true, v2));
        assertEquals("기간에 202609·202610·202611이 없으면 잠정이 아니다", Checker.provisionalLine(false, v2));
        Window one = new Window("202312", "202611", 1);
        assertEquals("기간에 202611이 들면 잠정이다", Checker.provisionalLine(true, one));
        assertEquals("기간에 202611이 없으면 잠정이 아니다", Checker.provisionalLine(false, one));
        String[][] want = {
            {"202701", "기간에 202611이나 202612나 202701이 들면 잠정이다", "기간에 202611·202612·202701이 없으면 잠정이 아니다"},
            {"202702", "기간에 202612나 202701이나 202702가 들면 잠정이다", "기간에 202612·202701·202702가 없으면 잠정이 아니다"},
        };
        for (String[] x : want) {
            Window w = new Window("202501", x[0], 3);
            assertEquals(x[1], Checker.provisionalLine(true, w));
            assertEquals(x[2], Checker.provisionalLine(false, w));
        }
    }
}
