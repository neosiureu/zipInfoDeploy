package com.zipinfo.data.history;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.fetch.Http;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** code.go.kr 받기(5단계 d판 4절): 얼린 쪽을 받은 고리와 같은 물음, 다시 부르기, 글자 꼴. */
class CodegoClientTest {
    static CodegoClient client(FakeCodego f, List<Long> slept) {
        return new CodegoClient(new Http(Duration.ofSeconds(2), Duration.ofSeconds(5)), f.base(), List.of(2, 5), slept::add);
    }

    @Test
    void theQueryIsTheLinkTheFrozenPagesCameFrom() {
        // 수집 기록·velog 초안의 code.go.kr 고리에서 시도·시군구만 자리표로 바꾼 것(한 쪽 300행)
        assertEquals("cPage=1&pageSize=300&sidoCd=99&sggCd=999&umdCd=*&riCd=*&disuseAt=ALL&codeseId=00002&chkHigh=0&chkCrtDt=0"
                + "&chkClsDt=0&chkWantCnt=3&searchOk=0", CodegoClient.query("99", "999"));
        assertEquals(List.of("99", "999"), List.of(CodegoClient.target("99_999")));
        assertEquals(List.of("99", "*"), List.of(CodegoClient.target("99_all")));
        for (String bad : List.of("99_99", "9_999", "99-999", "99_ALL", "99_999.html", "")) {
            assertNull(CodegoClient.target(bad), bad);
        }
    }

    @Test
    void eachFrozenPageComesBackAsItWasSaved() throws Exception {
        Path dir = CodegoPagesTest.FROZEN;
        try (FakeCodego f = new FakeCodego(FakeCodego.serving(dir))) {
            List<Long> slept = new ArrayList<>();
            CodegoClient c = client(f, slept);
            for (String page : CodegoPages.pageNames(dir)) {
                String[] t = CodegoClient.target(page);
                String text = c.page(t[0], t[1]);
                assertArrayEquals(Files.readAllBytes(dir.resolve(page + ".html")), text.getBytes(StandardCharsets.UTF_8), "쪽 바이트 그대로");
                assertEquals(1, f.calls(page));
            }
            assertEquals(24, f.total.get());
            assertEquals(List.of(), slept);
        }
    }

    @Test
    void statusErrorsAndDropsAreCalledAgainTwiceButBadBytesAreNot() throws Exception {
        try (FakeCodego f = new FakeCodego((page, n) -> n <= 2 ? new FakeCodego.Reply(503, new byte[0])
                : FakeCodego.Reply.page("쪽 " + n))) {
            List<Long> slept = new ArrayList<>();
            assertEquals("쪽 3", client(f, slept).page("99", "999"));
            assertEquals(List.of(2000L, 5000L), slept);
        }
        try (FakeCodego f = new FakeCodego((page, n) -> new FakeCodego.Reply(503, new byte[0]))) {
            List<Long> slept = new ArrayList<>();
            CodegoClient.Refused e = assertThrows(CodegoClient.Refused.class, () -> client(f, slept).page("99", "999"));
            assertEquals("응답 503", e.getMessage());
            assertEquals(3, f.total.get());
        }
        try (FakeCodego f = new FakeCodego((page, n) -> FakeCodego.Reply.drop())) {
            IOException e = assertThrows(IOException.class, () -> client(f, new ArrayList<>()).page("99", "*"));
            assertFalse(e instanceof CodegoClient.Refused);
            // 끊김도 두 번 다시 부른다(JDK 클라이언트가 닫힌 연결에서 GET을 한 번 더 보내기도 해서 서버가 받은 수는 3 이상이다)
            assertTrue(f.total.get() >= 3, String.valueOf(f.total.get()));
            assertEquals(f.total.get(), f.calls("99_all"));
        }
        try (FakeCodego f = new FakeCodego((page, n) -> new FakeCodego.Reply(200, new byte[] {(byte) 0xEC, (byte) 0x95, 0x41}))) {
            CodegoClient.Refused e = assertThrows(CodegoClient.Refused.class, () -> client(f, new ArrayList<>()).page("99", "999"));
            assertEquals("답이 UTF-8로 읽히지 않는다", e.getMessage());
            assertEquals(1, f.total.get(), "글자 꼴이 바뀐 것이라 다시 부르지 않는다");
        }
        // 예외 글에는 주소(지역 코드)가 없다
        try (FakeCodego f = new FakeCodego((page, n) -> new FakeCodego.Reply(404, new byte[0]))) {
            IOException e = assertThrows(IOException.class, () -> client(f, new ArrayList<>()).page("98", "765"));
            assertFalse(String.valueOf(e.getMessage()).contains("765"), e.getMessage());
        }
    }
}
