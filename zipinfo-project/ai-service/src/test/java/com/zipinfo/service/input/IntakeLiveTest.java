package com.zipinfo.service.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.zipinfo.ai.data.Listing;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.juso.JusoException;
import com.zipinfo.data.juso.JusoPager;
import com.zipinfo.data.juso.LiveAddress;
import com.zipinfo.service.Frozen;
import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 운영의 주소 원천(ai-data LiveAddress)을 붙인 입력 길. 도로명주소 키 변수가 없는 일꾼(7-1 설계 g판 4.2·4.7, e판)을 흉내 낸다:
 * 부르는 쪽을 지을 때 키 갈래 JusoException이 난다.
 * <ul>
 * <li>쌓인 주소(얼린 파일 사본)로 풀리는 매물은 부르지 않고 지난다. 줄인 시도 꼴도 온 이름으로 바꿔 쌓인 검색어로 찾는다.</li>
 * <li>쌓이지 않은 검색어(지번 꼴)는 RETRY_LATER(ADDRESS_CALL)이고 키 갈래 표시가 선다. 알림 줄 JUSO_KEY는 7-1b·c가 쓴다.</li>
 * </ul>
 */
class IntakeLiveTest {

    @Test
    void cachedAddressesWithoutKey(@TempDir Path tmp) throws Exception {
        int[] built = {0};
        Supplier<JusoClient> noKey = () -> {
            built[0]++;
            throw new JusoException("키 변수가 없다", true);
        };
        LiveAddress live = LiveAddress.open(tmp.resolve("juso/juso_road.csv"), Frozen.JUSO, noKey, new JusoPager(Clock.systemUTC(), ms -> {}, 0));
        Intake intake = new Intake(live);
        List<Map<String, String>> rows = Frozen.listings();
        int ok = 0;
        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> r = rows.get(i);
            Map<String, String> in = new HashMap<>();
            for (String k : Listing.NINE) {
                in.put(k, r.get(k));
            }
            String[] p = r.get("stockAddress").split("\\^\\^\\^", -1);
            String first = p[1].substring(0, p[1].indexOf(' '));
            List<String> others = Sido.others(first);
            assertTrue(!others.isEmpty(), "시도 표에 있는 시도");
            String shortSi = others.get(0);
            in.put("stockAddress", p[0] + "^^^" + shortSi + p[1].substring(first.length()) + "^^^상세");
            Intake.Prepared got = intake.prepare(in, a -> true);
            ok += got.fields().get("stockAddress").equals(r.get("stockAddress")) && got.complexId().equals(r.get("complex_id")) ? 1 : 0;
        }
        assertEquals(75, ok, "쌓인 주소로 풀린 수");
        assertEquals(0, built[0], "쌓인 주소만 찾으면 부르는 쪽을 짓지 않는다");
        assertEquals(0, live.calls());

        Map<String, String> r = rows.get(0);
        Map<String, String> in = new HashMap<>();
        for (String k : Listing.NINE) {
            in.put(k, r.get(k));
        }
        String zip = r.get("stockAddress").split("\\^\\^\\^", -1)[0];
        in.put("stockAddress", zip + "^^^가나시 가나동 1-2^^^");
        try {
            intake.prepare(in, a -> true);
            fail("쌓이지 않은 검색어는 막혀야 한다");
        } catch (Refusal e) {
            assertEquals(Kind.RETRY_LATER, e.kind());
            assertEquals(Refusal.Cause.ADDRESS_CALL, e.cause());
            assertTrue(e.jusoKey(), "키 갈래 표시");
        }
        assertEquals(1, built[0], "부르는 쪽을 한 번 지으려 했다");
        System.out.println("주소 원천(LiveAddress, 키 없음): 쌓인 주소로 75개 풀림, 부르기 0번. 새 검색어는 RETRY_LATER와 키 갈래 표시");
    }
}
