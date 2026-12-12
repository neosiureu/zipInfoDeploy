package com.zipinfo.service.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.zipinfo.service.Frozen;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 시험 A3(7-1 설계 g판 4.3·7절): 이름 꼴. 75개가 그대로 지나고, 막힘 꼴은 막힌다. 이름은 찍지 않는다. */
class NamesTest {

    @Test
    void frozenNamesPassUnchanged() throws Exception {
        List<Map<String, String>> rows = Frozen.listings();
        int same = 0;
        for (Map<String, String> r : rows) {
            String n = r.get("stockName");
            same += Names.clean(n).equals(n) ? 1 : 0;
            String nfd = Normalizer.normalize(n, Normalizer.Form.NFD);
            assertTrue(n.equals(Names.clean(" " + nfd + " ")), "NFD로 와도 NFC로 맞추고 앞뒤 빈칸을 뗀다(이름은 찍지 않는다)");
        }
        assertEquals(75, same);
        System.out.println("A3 이름 75개 그대로 지남");
    }

    @Test
    void blockedForms() {
        for (String s : new String[] {null, "", "   ", "가".repeat(31), "가\n나", "가\t나", "가\r나", "가<나", "가>나", "가{나", "가}나",
                "가\"나", "가'나", "가\\나", "ㄱㄴ", "가·나", "가&나", "가.나", "가😀", "가\u0000나", "가 나", "가　나",
                "가​나", "가/나", "가#나"}) {
            try {
                Names.clean(s);
                fail("막혀야 하는 이름이 지났다");
            } catch (Refusal r) {
                assertEquals(Kind.INPUT_SHAPE, r.kind());
            }
        }
    }

    @Test
    void allowedForms() throws Exception {
        assertEquals("가".repeat(30), Names.clean("가".repeat(30)));
        assertEquals("가나 Ⅱ단지(1-2), Ab3", Names.clean("　가나 Ⅱ단지(1-2), Ab3\t"));
        assertEquals("가  나", Names.clean("가  나"), "가운데 빈칸은 그대로 둔다");
    }
}
