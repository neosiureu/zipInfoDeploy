package com.zipinfo.service.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.service.Frozen;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * toString에 매물 글이 없다(상대 검토, 7-1a 중간 판 a의 제안 2). 로그·예외 글·단언 실패 글로 새어 나갈 길을 막는다.
 * 대상: Fields.Checked, Addresses.Resolved, Addresses.RoadTail, Intake.Prepared, Questions.Question.
 * 이름, 주소(받은 글과 다시 만든 글), 우편번호, 단지 ID와 그 칸(지역 코드, 읍면동), 수, 질문 글이 들면 안 된다. 실패 글에도 값은 넣지 않는다.
 */
class RedactTest {

    @Test
    void toStringsCarryNoListingText() throws Exception {
        AddressBook book = Frozen.book();
        Intake intake = new Intake(book);
        Addresses addresses = new Addresses(book);
        Questions questions = Questions.load(Frozen.TEMPLATES);
        int checked = 0;
        for (Map<String, String> r : Frozen.listings()) {
            Map<String, String> in = new HashMap<>();
            for (String k : Listing.NINE) {
                in.put(k, r.get(k));
            }
            Fields.Checked c = Fields.check(in);
            Addresses.Resolved a = addresses.resolve(r.get("stockAddress"), r.get("stockForm"));
            Intake.Prepared p = intake.prepare(in, x -> true);
            String[] parts = r.get("stockAddress").split("\\^\\^\\^", -1);
            String body = AddressBook.clean(parts[1]);
            String shown = c + "|" + a + "|" + p + "|" + Addresses.roadTail(body.split(" "));
            List<String> secrets = new ArrayList<>(List.of(r.get("stockName"), body, a.address(), parts[0], a.complexId(),
                    r.get("stockSellPrice")));
            String[] cid = a.complexId().split("\\|");
            secrets.add(cid[1]);
            secrets.add(cid[2]);
            String road = body.split(" ")[body.split(" ").length - 2];
            secrets.add(road);
            for (String t : List.of("T1", "T2", "T3")) {
                Questions.Question q = questions.pick(p.complexId(), p.deal(), t, t.equals("T3") ? 3 : null, p.name());
                shown += "|" + q;
                secrets.add(q.text());
            }
            for (String s : secrets) {
                assertTrue(!shown.contains(s), "toString에 매물 글이 들었다(값은 찍지 않는다)");
                checked++;
            }
        }
        assertEquals(75 * 12, checked);
        System.out.println("toString 가림: 매물 75개, 글 " + checked + "개가 들지 않음");
    }
}
