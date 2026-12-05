package com.zipinfo.data.version;

import static com.zipinfo.data.version.DiffTest.assertNoCodesOrNames;
import static com.zipinfo.data.version.DiffTest.diff;
import static com.zipinfo.data.version.DiffTest.item;
import static com.zipinfo.data.version.DiffTest.put;
import static com.zipinfo.data.version.DiffTest.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.fetch.TestClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * f판 4단계 가르기(4-2 설계 a판 2절): 얼린 날이 2026-11-10인 판과 20일 뒤 make 판을 가짜 국토부로 만들어 댄다.
 * 갈래마다 하나 이상을 넣고 수를 손으로 센 값과 댄다.
 */
class Plan4LabTest {
    @TempDir
    Path tmp;

    /** 아파트 매매 한 건(다동, 30,000, 59.9, 5층, 2015년). */
    static Map<String, String> trade(int y, int m, int d) {
        return item("dealAmount", "30,000", "cdealType", "", "cdealDay", "", "excluUseAr", "59.9", "dealYear", String.valueOf(y),
                "dealMonth", String.valueOf(m), "dealDay", String.valueOf(d), "floor", "5", "buildYear", "2015", "jibun", "12-3",
                "umdNm", "다동", "aptNm", "가상apt", "landCd", "1", "aptSeq", "11111-2");
    }

    /** 아파트 전세 한 건(가동, 계약 구분·기간 있음). */
    static Map<String, String> rent(int d, String deposit) {
        return item("deposit", deposit, "monthlyRent", "0", "excluUseAr", "84.97", "dealYear", "2025", "dealMonth", "5",
                "dealDay", String.valueOf(d), "floor", "3", "buildYear", "2010", "jibun", "12-3", "umdNm", "가동", "aptNm", "가상apt",
                "contractType", "신규", "contractTerm", "25.05~27.05");
    }

    static Map<String, String> cancelled(Map<String, String> it, String day) {
        return with(it, "cdealType", "O", "cdealDay", day);
    }

    @Test
    void theRulesOfPlanFSplitTheRowsAndTheScreenShowsOnlyCounts() throws Exception {
        // 2026-11-10 22:42 한국 시각에 옛 판을 만든다(받은 시각 첫날 = 얼린 날)
        try (Lab lab = Lab.b(tmp, new TestClock(Instant.parse("2026-11-10T13:42:00Z")))) {
            lab.pages.clear();
            String k1 = "apt_trade|22222|202503";
            String k2 = "apt_rent|22221|202505";
            String k3 = "apt_trade|22222|202610";
            String k4 = "apt_trade|22222|202608";
            String k5 = "apt_trade|22222|202504";
            Map<String, String> t1 = trade(2025, 3, 9);
            Map<String, String> t2 = trade(2025, 3, 10);
            Map<String, String> t3 = trade(2025, 3, 11);
            Map<String, String> t4 = trade(2025, 3, 12);
            Map<String, String> t5 = trade(2025, 3, 13);
            Map<String, String> t6 = trade(2025, 3, 14);
            Map<String, String> t7 = trade(2025, 3, 16);
            Map<String, String> t8 = trade(2025, 3, 17);
            Map<String, String> t9 = trade(2025, 3, 19);
            put(lab, k1, List.of(t1, t2, t3, t4, t5, t6, t6, t7, t8, t9));
            Map<String, String> r1 = rent(5, "10,000");
            Map<String, String> r2 = rent(6, "20,000");
            Map<String, String> r3 = rent(7, "30,000");
            Map<String, String> r4 = rent(8, "40,000");
            put(lab, k2, List.of(r1, r2, r3, r4));
            Map<String, String> p1 = trade(2026, 10, 3);
            put(lab, k3, List.of(p1));
            Map<String, String> q1 = trade(2026, 8, 2);
            put(lab, k4, List.of(q1));
            // 겹친 셋(u)과 겹친 둘(v), 얼린 날 앞에 이미 해제된 것(z)
            Map<String, String> u = trade(2025, 4, 20);
            Map<String, String> v = trade(2025, 4, 22);
            Map<String, String> z = cancelled(trade(2025, 4, 24), "26.06.01");
            put(lab, k5, List.of(u, u, u, v, v, z));
            assertEquals(0, lab.make());
            String v1 = lab.current();
            // 20일 뒤(2026-11-30)의 국토부. 같은 11월이라 두 판의 창이 같다(창이 다른 두 판은 WindowLabTest)
            put(lab, k1, List.of(t1,
                    cancelled(t2, "26.11.10"),                                   // 해제: 얼린 날 당일
                    cancelled(t3, "26.10.11"),                                   // 해제: 얼린 날 앞 30일 첫날
                    with(t4, "dealAmount", "31,000"),                            // 정정
                    with(t5, "jibun", "12-4"),                                   // 열쇠 칸(지번) 정정 → 그 밖 둘
                    t6,
                    cancelled(t6, "26.10.10"),                                   // 겹친 둘 가운데 하나 해제: 앞 31일
                    with(t8, "rgstDate", "26.11.20"),                            // 줄을 만들지 않는 칸만 바뀜 → 같음
                    cancelled(t9, "오늘"),                                        // 해제: 날 모름
                    with(trade(2025, 3, 15), "dealAmount", "40,000", "floor", "9", "excluUseAr", "84.0"),  // 그 밖 더해짐
                    cancelled(with(trade(2025, 3, 21), "dealAmount", "41,000"), "26.11.25")));         // 짝 없는 해제
            put(lab, k2, List.of(with(r1, "monthlyRent", "50"),                  // 전세→월세: 열쇠(deal)가 바뀜 → 그 밖 둘
                    with(r2, "deposit", "25,000"),                               // 정정
                    with(r3, "excluUseAr", "70.5", "floor", "4"),                // 칸 둘 → 그 밖 둘
                    with(r4, "dealDay", "18", "floor", "9", "excluUseAr", "70.1"),  // 칸 셋: 원문 짝 없음 → 그 밖 둘
                    with(rent(25, "77,000"), "floor", "11", "contractType", "", "contractTerm", ""),  // 계약 칸 빔
                    with(rent(26, "99,000"), "floor", "12", "contractType", "")));   // 계약 칸 하나만 빔 → 빈 것으로 세지 않는다
            put(lab, k3, List.of(with(p1, "dealAmount", "31,000"),                // 정정
                    with(trade(2026, 10, 11), "dealAmount", "50,000", "floor", "7"),   // 늦은 신고 첫날
                    with(trade(2026, 10, 10), "dealAmount", "60,000", "floor", "8")));  // 그 앞날: 그 밖 더해짐
            put(lab, k4, List.of(q1, with(trade(2026, 8, 20), "dealAmount", "45,000", "floor", "2")));
            // u: 원문 짝짓기에서 첫째는 칸 둘이 다른 w와, 둘째는 해제와 짝지어진다 → 해제는 둘째(원문이 해제된 줄)로 센다
            // v: 새로 생긴 O 줄 셋(날이 다름)에 옛 줄 둘 → 이른 날 둘을 쓴다. z: 옛 O 줄은 그대로라 새로 생긴 것이 아니다
            put(lab, k5, List.of(with(u, "dealAmount", "33,000", "floor", "6"), cancelled(u, "26.11.12"),
                    cancelled(v, "26.11.20"), cancelled(v, "26.10.15"), cancelled(v, "26.10.01"), z));
            lab.clock.advance(Duration.ofDays(20));
            assertEquals(0, lab.make());
            String v2 = lab.current();
            String s = diff(lab, 0, v1, v2);
            assertNoCodesOrNames(s);
            assertTrue(s.contains("- 옛 판: 다 만든 판 | make | 받은 시각 2026-11-10T22:42:00~"), s);
            assertTrue(s.contains("\n[원문] 바뀐 칸 API마다: apt_trade(cdealDay+cdealType 7, dealAmount 2, dealAmount+floor 1, jibun 1, rgstDate 1)"
                    + " | apt_rent(deposit 1, excluUseAr+floor 1, monthlyRent 1)\n"), s);
            assertTrue(s.contains("\n[가르기] 얼린 날 2026-11-10(옛 판 받은 첫날) | 늦은 신고: 계약일 2026-10-11부터 | 멈출 곳 달: 202607까지"
                    + " | 가르는 달: 202311~202610(두 판 창이 겹치는 달), 그 밖 달의 줄 옛 0 새 0\n"), s);
            assertTrue(s.contains("\n[가르기] 옛 21 = 같음 4 + 해제 7 + 정정 3 + 그 밖 빠짐 7\n"), s);
            assertTrue(s.contains("\n[가르기] 새 18 = 같음 4 + 정정 3 + 늦은 신고 1 + 그 밖 더해짐 10\n"), s);
            assertTrue(s.contains("\n[가르기] 해제 7: 얼린 날과 그 뒤 2, 앞 30일 안 2, 그보다 앞 2, 날 모름 1 | 새로 생긴 해제 줄 9(짝 없이 남은 것 2)"
                    + " | 다듬은 칸 다름 0\n"), s);
            assertTrue(s.contains("\n[가르기] 셈 대기: API마다 두 식 맞음, 같음 − 다듬은 칸 다름 = replay_trades 같음 맞음, 해제 + 정정 + 그 밖 빠짐"
                    + " + 다듬은 칸 다름 = 옛에만 맞음, 정정 + 늦은 신고 + 그 밖 더해짐 + 다듬은 칸 다름 = 새에만 맞음, 새로 생긴 해제 줄 = cancels"
                    + " 새에만 맞음\n"), s);
            assertTrue(s.contains("\napt_trade 17 12 | 4 | 2 2 2 1 | 2 | 1 | 4 5 | 0\napt_rent 4 6 | 0 | 0 0 0 0 | 1 | 0 | 3 5 | 0\n"
                    + "rh_trade 0 0 | 0 | 0 0 0 0 | 0 | 0 | 0 0 | 0\n"), s);
            assertTrue(s.contains("\n202503 10 6 | 3 | 1 1 1 1 | 1 | 0 | 2 2 | 0\n"), s);
            assertTrue(s.contains("\n202504 5 1 | 0 | 1 1 1 0 | 0 | 0 | 2 1 | 0\n"), s);
            assertTrue(s.contains("\n202505 4 6 | 0 | 0 0 0 0 | 1 | 0 | 3 5 | 0\n"), s);
            assertTrue(s.contains("\n202608 1 2 | 1 | 0 0 0 0 | 0 | 0 | 0 1 | 0\n"), s);
            assertTrue(s.contains("\n202610 1 3 | 0 | 0 0 0 0 | 1 | 1 | 0 1 | 0\n"), s);
            assertTrue(s.contains("\n[멈출 곳] 202607까지 API마다: (그 밖 빠짐 + 그 밖 더해짐) ÷ 옛 줄. 0.1%를 넘으면 넘음(f판: 멈추고 본다)\n"
                    + "apt_trade 4 + 3 = 7 ÷ 15 = 46.6667% 넘음\napt_rent 3 + 5 = 8 ÷ 4 = 200.0000% 넘음\n"
                    + "rh_trade 0 + 0 = 0 ÷ 0 = - (옛 줄 0, 셈 안 함)\n"), s);
            assertTrue(s.contains("\n[멈출 곳] 넘은 API 2개: apt_trade, apt_rent → 멈추고 본다(f판). 먼저 [그 밖 갈래]를 본다\n"), s);
            assertTrue(s.contains("\n[바뀐 몫] (정정 + 늦은 신고 + 그 밖 더해짐) ÷ 그 달 옛 줄(%). 셋째 달(잠정 두 달 바로 앞)은 202608\n"
                    + "API 202608 202609 202610\napt_trade 100.00 - 300.00\napt_rent - - -\n"), s);
            assertTrue(s.contains("\n[바뀐 몫] 셋째 달 202608이 1%를 넘는 API: apt_trade 100.00%\n"), s);
            assertTrue(s.contains("\napt_trade 빠짐 4 = 가 2 + 나 2 + 다 0 + 라 0 | 더해짐 3 = 가 2 + 나 1 + 다 0 + 라 0\n"
                    + "apt_rent 빠짐 3 = 가 2 + 나 1 + 다 0 + 라 0 | 더해짐 5 = 가 2 + 나 3 + 다 0 + 라 0\n"), s);
            assertTrue(s.contains("\n[그 밖 갈래] (가)의 바뀐 칸(빠짐과 더해짐 줄 수, 많은 차례): apt_trade: dealAmount+floor 2, jibun 2"
                    + " | apt_rent: excluUseAr+floor 2, monthlyRent 2\n"), s);
            assertTrue(s.contains("\napt_rent 1/3(33.33%) | 0.00%\nrh_rent 0/0 | -\noffi_rent 0/0 | -\n"), s);
            assertTrue(s.endsWith("자세한 것(값이 들어 있어 보내지 않는다): diffs/" + v1 + "_" + v2 + " 파일 8개\n대 보기 끝\n"), s);
            // 자세한 것: 같음이 아닌 줄마다 한 줄(옛 17, 새 14)과 머리줄
            Path d = lab.root.dir.resolve("diffs").resolve(v1 + "_" + v2);
            List<String> plan = Files.readAllLines(d.resolve("plan4.tsv"), StandardCharsets.UTF_8);
            assertEquals(1 + 17 + 14, plan.size(), String.join("\n", plan));
            assertTrue(plan.stream().anyMatch(x -> x.startsWith("옛\t해제(얼린 날과 그 뒤)\t26.11.12\t바뀜\tcdealDay+cdealType\t") && x.contains("\t202504\t1\t1\t20\t")),
                    "겹친 셋 가운데 원문이 해제된 둘째가 해제다\n" + String.join("\n", plan));
            assertTrue(plan.stream().anyMatch(x -> x.startsWith("옛\t해제(그보다 앞)\t26.10.01\t") && x.contains("\t202504\t1\t3\t22\t")),
                    "이른 해제 날부터 쓴다\n" + String.join("\n", plan));
            assertTrue(plan.get(0).startsWith("side\tclass\tday_or_pair\traw\traw_tags\tbranch\tno_contract\tapi\tresp\tym\tpage\tpos\t"));
            assertTrue(plan.contains("옛\t해제(얼린 날과 그 뒤)\t26.11.10\t바뀜\tcdealDay+cdealType\t-\t-\tapt_trade\t22222\t202503\t1\t1\t10"
                    + "\t매매\tapt|22222|다동|0|12|3\t2222210300\t다동\t12-3\t가상apt\t59.9\t5\t2015\t30000\t\t\t다동"),
                    String.join("\n", plan));
            assertTrue(plan.stream().anyMatch(x -> x.startsWith("옛\t해제(그보다 앞)\t26.10.10\t바뀜\tcdealDay+cdealType\t") && x.contains("\t1\t6\t14\t")),
                    "겹친 둘 가운데 원문이 해제된 쪽(쪽 안 6번째)이 해제로 짝지어진다\n" + String.join("\n", plan));
            assertTrue(plan.stream().anyMatch(x -> x.startsWith("새\t그 밖\t-\t바뀜\tjibun\t가\t-\tapt_trade\t22222\t202503\t1\t4\t13\t")),
                    String.join("\n", plan));
            assertTrue(plan.stream().anyMatch(x -> x.startsWith("새\t그 밖\t-\t새에만\t-\t나\t1\tapt_rent\t22221\t202505\t1\t4\t25\t전세\t")),
                    String.join("\n", plan));
            assertTrue(plan.stream().anyMatch(x -> x.startsWith("새\t늦은 신고\t-\t새에만\t-\t-\t-\tapt_trade\t22222\t202610\t1\t1\t11\t")),
                    String.join("\n", plan));
        }
    }
}
