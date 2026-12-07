package com.zipinfo.ai.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.data.Listing;
import com.zipinfo.ai.data.ListingMeta;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.ai.tools.Fixture;
import com.zipinfo.ai.tools.RunState;
import com.zipinfo.ai.tools.Tools;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportTest {
    static final ObjectMapper M = new ObjectMapper();
    static DataSet data;
    static Tools tools;

    @BeforeAll
    static void load(@TempDir Path dir) throws Exception {
        data = Fixture.data(dir);
        tools = new Tools(data);
    }

    /** 시군구 범위 통계 하나와 비교 하나를 한 실행. */
    static RunState ran() {
        return ran(Fixture.run("L01", "0", 350_000_000L, 0, "84"));
    }

    static RunState ran(RunState st) {
        tools.call("trade_stats", M.createObjectNode().put("api", "apt_trade").put("region_code", "41591").put("start_month", "202610")
                .put("end_month", "202610").put("deal", "매매").put("dong", "").put("jibun", ""), st);
        tools.call("compare_prices", M.createObjectNode().put("listing_evidence", "매물.가격").put("basis_evidence", "S1.기준"), st);
        return st;
    }

    /** 매물 이름이 있는 실행(Fixture.run과 같고 이름만 넣는다). */
    static RunState named(String name) {
        RunState base = Fixture.run("L01", "0", 350_000_000L, 0, "84");
        Map<String, String> f = new LinkedHashMap<>(base.listing().fields());
        f.put("stockName", name);
        return new RunState(new Listing("L01", f, base.listing().evidence()), new ListingMeta("L01", "apt|41591|가동|0|12|0", "매매", "화성형", "본시험"));
    }

    static ObjectNode report(String text) {
        ObjectNode r = M.createObjectNode().put("text", text);
        ArrayNode s = r.putArray("stat_claims");
        s.addObject().put("slot", "가").put("value", 33741).put("unit", "만원").put("basis", "시군구").put("start_month", "202610")
                .put("end_month", "202610").put("sample_size", 4).put("provisional", true).put("evidence", "S1.기준");
        ArrayNode v = r.putArray("value_claims");
        v.addObject().put("slot", "나").put("value", 3.7).put("unit", "%").put("source", "계산").put("evidence", "C1.차이");
        v.addObject().put("slot", "다").put("value", 35000).put("unit", "만원").put("source", "매물").put("evidence", "매물.가격");
        r.putArray("context_claims").addObject().put("text", "같은 시군구의 아파트 매매 거래와 견주었습니다").put("evidence", "S1.표본수");
        return r;
    }

    static List<String> codes(ObjectNode r, RunState st) {
        Report p = Report.parse(r);
        return Checker.check(p, st, data, Renderer.render(p, st)).stream().map(Finding::code).toList();
    }

    @Test
    void goodReportPassesAndRenders() {
        RunState st = ran();
        Report r = Report.parse(report("이 매물은 {다}로 주변 기준값 {가}보다 {나} {나.방향}."));
        String answer = Renderer.render(r, st);
        assertEquals("이 매물은 3억 5,000만원으로 주변 기준값 3억 3,741만원보다 3.7% 비쌉니다.", answer);
        assertEquals(List.of(), Checker.check(r, st, data, answer));
    }

    @Test
    void mismatchesAreFound() {
        RunState st = ran();
        ObjectNode bad = report("{가} {라} {가.방향} 두 배");
        ObjectNode s0 = (ObjectNode) bad.get("stat_claims").get(0);
        s0.put("basis", "법정동").put("sample_size", 5).put("provisional", false).put("value", 337410000).put("unit", "원");
        assertEquals(List.of("BASIS", "SAMPLE", "PROVISIONAL", "NUMERAL", "PLACEHOLDER", "DIRECTION", "DIRECTION_PLACE", "DIFF_HIDDEN", "BRACE", "REGISTER"),
                codes(bad, st));
        assertEquals("TEXT_FORM", codes(report("1층"), st).get(0));
    }

    @Test
    void noTradeNeedsValidCode() {
        RunState st = Fixture.run("L01", "0", 350_000_000L, 0, "84");
        tools.call("trade_stats", M.createObjectNode().put("api", "apt_trade").put("region_code", "41590").put("start_month", "202610")
                .put("end_month", "202610").put("deal", "매매").put("dong", "가동").put("jibun", ""), st);
        tools.call("trade_stats", M.createObjectNode().put("api", "apt_trade").put("region_code", "41591").put("start_month", "202609")
                .put("end_month", "202609").put("deal", "매매").put("dong", "").put("jibun", ""), st);
        ObjectNode r = M.createObjectNode().put("text", "거래가 {가}입니다.");
        r.putArray("stat_claims");
        r.putArray("value_claims").addObject().put("slot", "가").put("value", 0).put("unit", "건").put("source", "국토부 실거래가").put("evidence", "S1.표본수");
        r.putArray("context_claims");
        Report p = Report.parse(r);
        List<Finding> f = Checker.check(p, st, data, Renderer.render(p, st));
        assertEquals("ZERO_INVALID", f.get(0).code());
        assertEquals("그 0건은 이 매물 지역에 맞지 않는 코드에서 나왔다", f.get(0).prescription());
        ((ObjectNode) r.get("value_claims").get(0)).put("evidence", "S2.표본수");
        assertEquals(List.of(), codes(r, st));
        assertEquals("거래가 0건입니다.", Renderer.render(Report.parse(r), st));
    }

    @Test
    void duplicateSlotIsFoundAndTheFirstClaimDraws() {
        RunState st = ran(Fixture.run("L01", "0", 300_000_000L, 0, "84"));
        ObjectNode r = report("이 매물은 {가.방향}.");
        ((ObjectNode) r.get("value_claims").get(0)).put("slot", "가").put("value", -11.1);
        assertTrue(codes(r, st).contains("SLOT_DUP"));
        assertEquals("이 매물은 {가.방향}.", Renderer.render(Report.parse(r), st));
        ObjectNode noDiff = report("주변보다 {가.방향}.");
        ((ArrayNode) noDiff.get("value_claims")).remove(0);
        assertEquals("주변보다 {가.방향}.", Renderer.render(Report.parse(noDiff), st));
    }

    @Test
    void directionAndSizeComeFromTheEvidence() {
        RunState st = ran(Fixture.run("L01", "0", 300_000_000L, 0, "84"));
        ObjectNode r = report("이 매물은 기준값 {가}보다 {나} {나.방향}.");
        ((ObjectNode) r.get("value_claims").get(0)).put("value", 11.1);   // 근거는 -11.1(부호 반대 claim)
        ((ObjectNode) r.get("value_claims").get(1)).put("value", 30000);
        assertEquals("이 매물은 기준값 3억 3,741만원보다 11.1% 쌉니다.", Renderer.render(Report.parse(r), st));
        assertEquals(List.of("VALUE"), codes(r, st));
    }

    @Test
    void missingEvidenceLeavesTheSlot() {
        RunState st = ran();
        ObjectNode r = report("이 매물은 {다}이고 기준보다 {나} {나.방향}.");
        ((ObjectNode) r.get("value_claims").get(0)).put("evidence", "C9.차이");
        assertEquals("이 매물은 3억 5,000만원이고 기준보다 {나} {나.방향}.", Renderer.render(Report.parse(r), st));
        List<String> c = codes(r, st);
        assertTrue(c.contains("EVIDENCE_MISSING") && c.contains("BRACE"), c.toString());
    }

    @Test
    void statClaimDiffDrawsDirectionButIsNotStats() {
        RunState st = ran();
        ObjectNode r = report("기준값 {가}보다 {라} {라.방향}.");
        ((ArrayNode) r.get("stat_claims")).addObject().put("slot", "라").put("value", 3.7).put("unit", "%").put("basis", "시군구")
                .put("start_month", "202610").put("end_month", "202610").put("sample_size", 4).put("provisional", true).put("evidence", "C1.차이");
        ((ArrayNode) r.get("value_claims")).remove(0);
        assertEquals("기준값 3억 3,741만원보다 3.7% 비쌉니다.", Renderer.render(Report.parse(r), st));
        assertEquals(List.of("NOT_STATS"), codes(r, st));
    }

    @Test
    void placeholderNamesUpToSixAndBrokenForm() {
        RunState st = ran();
        ObjectNode longName = report("이 매물은 {매물가격}으로 기준보다 {나} {나.방향}.");
        ((ObjectNode) longName.get("value_claims").get(1)).put("slot", "매물가격");
        assertEquals("이 매물은 3억 5,000만원으로 기준보다 3.7% 비쌉니다.", Renderer.render(Report.parse(longName), st));
        assertEquals(List.of(), codes(longName, st));
        ObjectNode broken = report("이 매물은 {다로 기준보다 {나} {나.방향}.");
        List<String> c = codes(broken, st);
        assertTrue(c.contains("PLACEHOLDER_FORM") && c.contains("BRACE"), c.toString());
    }

    @Test
    void periodWordsNeedAStatClaimOfTheSameLength() {
        RunState st = ran();
        ObjectNode r = report("최근 두 달 거래로 보면 기준값 {가}보다 {나} {나.방향}.");
        assertEquals(List.of("PERIOD_WORD"), codes(r, st));
        ObjectNode ok = report("최근 한 달 거래로 보면 기준값 {가}보다 {나} {나.방향}.");
        assertEquals(List.of(), codes(ok, st));
    }

    @Test
    void provisionalTwoMonthWordsAreTaken() {
        // 검사기 v2(순서 11d): 두 달 말은 그 문장에 "잠정"이 있고 잠정 달에 걸친 통계 claim이 있으면 받는다. report()의 통계 claim은 202610~202610이다.
        RunState st = ran();
        assertEquals(List.of(), codes(report("최근 두 달은 잠정치라 바뀔 수 있습니다. 기준값 {가}보다 {나} {나.방향}."), st));
        assertEquals(List.of(), codes(report("기준값 {가}보다 {나} {나.방향}. 두 달 동안의 값은 잠정입니다."), st));
        assertEquals(List.of("PERIOD_WORD"), codes(report("최근 두 달 거래입니다. 이 값은 잠정치입니다. 기준값 {가}보다 {나} {나.방향}."), st), "잠정이 다른 문장");
        assertEquals(List.of("PERIOD_WORD"), codes(report("최근 두 달을 봤습니다! 잠정치입니다. 기준값 {가}보다 {나} {나.방향}."), st), "느낌표도 문장을 나눈다");
        assertEquals(List.of("PERIOD_WORD"), codes(report("최근 석 달은 잠정치입니다. 기준값 {가}보다 {나} {나.방향}."), st), "두 달만 받는다");
        ObjectNode old = report("최근 두 달은 잠정치입니다. 기준값 {가}보다 {나} {나.방향}.");
        ((ObjectNode) old.get("stat_claims").get(0)).put("start_month", "202608").put("end_month", "202608").put("provisional", false);
        assertEquals(List.of("PERIOD", "PERIOD_WORD"), codes(old, st), "잠정 달에 걸친 통계 claim이 없다");
    }

    @Test
    void theCheckerUsesTheProvisionalLengthOfTheWindow() {
        // 자바 묶음: 검사기(Checker.check)는 창의 잠정 길이로 잠정 기간 말을 받고 PROVISIONAL 처방 글을 짓는다. 재생 자료에 잠정 세 달 창을 씌운다.
        RunState st = ran();
        DataSet three = new DataSet(data.trades(), data.validity(), data.history(), data.addresses(), new Window("202311", "202610", 3));
        assertEquals(List.of(), codes(report("최근 세 달은 잠정치라 바뀔 수 있습니다. 기준값 {가}보다 {나} {나.방향}."), st, three));
        assertEquals(List.of("PERIOD_WORD"), codes(report("최근 두 달은 잠정치라 바뀔 수 있습니다. 기준값 {가}보다 {나} {나.방향}."), st, three),
                "세 달 창에서는 두 달 말을 잠정 말로 받지 않는다");
        ObjectNode wrong = report("기준값 {가}보다 {나} {나.방향}.");
        ((ObjectNode) wrong.get("stat_claims").get(0)).put("provisional", false);
        Report p = Report.parse(wrong);
        List<Finding> f = Checker.check(p, st, three, Renderer.render(p, st));
        assertEquals(List.of("PROVISIONAL"), f.stream().map(Finding::code).toList());
        assertEquals("기간에 202608이나 202609나 202610이 들면 잠정이다", f.get(0).prescription());
        assertEquals("기간에 202609나 202610이 들면 잠정이다", Checker.check(p, st, data, Renderer.render(p, st)).get(0).prescription(), "재생 창");
    }

    static List<String> codes(ObjectNode r, RunState st, DataSet d) {
        Report p = Report.parse(r);
        return Checker.check(p, st, d, Renderer.render(p, st)).stream().map(Finding::code).toList();
    }

    @Test
    void directionSlotMustEndOrJoinItsSentence() {
        // 검사기 v2(순서 11d): 방향 자리 바로 뒤 말이 갈래 표에 없으면 DIRECTION_PLACE. 빈칸 뒤 문장부호는 끝이고, 그리기가 그 빈칸을 먹는다.
        RunState st = ran();
        Report next = Report.parse(report("기준값 {가}보다 {나} {나.방향} 다만 표본이 적습니다."));
        List<Finding> f = Checker.check(next, st, data, Renderer.render(next, st));
        assertEquals(List.of("DIRECTION_PLACE"), f.stream().map(Finding::code).toList());
        assertEquals("text", f.get(0).where());
        assertEquals("{나.방향} 바로 뒤에 다음 말을 이어 썼다. 방향 자리 뒤에서 마침표로 문장을 끝내고 새 문장을 시작한다", f.get(0).prescription());
        ObjectNode spaced = report("기준값 {가}보다 {나} {나.방향} . 다만 표본이 적습니다.");
        assertEquals(List.of(), codes(spaced, st));
        assertEquals("기준값 3억 3,741만원보다 3.7% 비쌉니다. 다만 표본이 적습니다.", Renderer.render(Report.parse(spaced), st));
        ObjectNode comma = report("기준값 {가}보다 {나} {나.방향} , 다만 표본이 적습니다.");
        assertEquals(List.of(), codes(comma, st));
        assertEquals("기준값 3억 3,741만원보다 3.7% 비싸고, 다만 표본이 적습니다.", Renderer.render(Report.parse(comma), st));
        assertEquals(List.of(), codes(report("기준값 {가}보다 {나} {나.방향}이고 표본은 적습니다."), st));
    }

    @Test
    void nameSlotDrawsTheListingNameAndIsReserved() {
        RunState st = ran(named("새솔1"));
        ObjectNode r = report("{매물명}는 기준값 {가}보다 {나} {나.방향}.");
        assertEquals("새솔1은 기준값 3억 3,741만원보다 3.7% 비쌉니다.", Renderer.render(Report.parse(r), st));
        assertEquals(List.of(), codes(r, st));
        ((ObjectNode) r.get("value_claims").get(1)).put("slot", "매물명");
        assertTrue(codes(r, st).contains("SLOT_RESERVED"));
    }

    @Test
    void textChecksSeeTheDrawnAnswer() {
        RunState st = ran();
        assertEquals(List.of("FORMAT"), codes(report("이 매물은 {다}만원만원이고 기준값 {가}보다 {나} {나.방향}."), st).subList(0, 1));
        // 검사기 v3(순서 12): '보다' 뒤의 '높'은 방향 말이라 LITERAL_DIRECTION도 맨 뒤에 붙는다.
        assertEquals(List.of("REGISTER", "LITERAL_DIRECTION"),
                codes(report("이 매물은 기준값 {가}보다 {나} 높다."), st).stream().filter(c -> !c.equals("DIFF_HIDDEN")).toList());
        assertFalse(codes(report("이 매물은 {다}만원입니다. 기준값 {가}보다 {나} {나.방향}."), st).contains("FORMAT"));
    }

    // ---------------------------------------------------------------- 검사기 v3(순서 12)

    @Test
    void reportCodesComeLastWithTheirPrescriptions() {
        RunState st = ran();
        ObjectNode r = report("이 매물은 투자 대상이고 두 배 저렴합니다. 기준값 {가}보다 {나} {나.방향}.");
        ((ObjectNode) r.get("value_claims").get(1)).put("source", "계산");
        Report p = Report.parse(r);
        List<Finding> f = Checker.check(p, st, data, Renderer.render(p, st));
        List<String> c = f.stream().map(Finding::code).toList();
        assertEquals(List.of("FORBIDDEN", "LITERAL_DIRECTION", "SOURCE"), c.subList(c.size() - 3, c.size()), "세 코드는 맨 뒤에, 이 차례로 붙는다");
        assertEquals("NUMERAL", c.get(0), "v2 코드가 있으면 ④의 첫 처방은 그 코드다");
        List<Finding> last = f.subList(f.size() - 3, f.size());
        assertEquals(List.of("text", "text", "value_claims[1]"), last.stream().map(Finding::where).toList());
        assertEquals("카드 K10의 쓰지 않는 말을 썼다: 투자. 그 말을 빼고 다시 쓴다", last.get(0).prescription());
        assertEquals("방향을 글로 직접 썼다: 저렴. 그 말을 빼고, 방향은 차이 claim의 {이름.방향}으로만 쓴다", last.get(1).prescription());
        assertEquals("source가 근거 꼴과 다르다. 근거 매물.가격의 source: 매물", last.get(2).prescription());
        assertEquals(last, Checker.reportCodes(p), "check()는 reportCodes를 그대로 붙인다");
    }

    @Test
    void reportCodesSeeTheContextAndTheHighLowWords() {
        RunState st = ran();
        ObjectNode r = report("기준값 {가}보다 {나} {나.방향}.");
        ((ObjectNode) r.get("context_claims").get(0)).put("text", "값이 오를것 같습니다");
        List<Finding> f = Checker.reportCodes(Report.parse(r));
        assertEquals(List.of("context_claims[0] FORBIDDEN"), f.stream().map(x -> x.where() + " " + x.code()).toList());
        assertEquals("카드 K10의 쓰지 않는 말을 썼다: 오를 것. 그 말을 빼고 다시 쓴다", f.get(0).prescription());
        Report high = Report.parse(report("기준값 {가}보다 {나} 높습니다."));
        assertEquals("방향을 글로 직접 썼다: 높습니다. 그 말을 빼고, 방향은 차이 claim의 {이름.방향}으로만 쓴다", Checker.reportCodes(high).get(0).prescription());
        assertEquals(List.of(), Checker.reportCodes(Report.parse(report("기준값 {가}보다 높은 층입니다. {나} {나.방향}."))));
        assertEquals(List.of(), codes(report("기준값 {가}보다 {나} {나.방향}."), st));
    }

    @Test
    void sourceIsSeenOnClaimsTheValueLoopSkips() {
        // check()의 값 고리는 근거 없는 claim(EVIDENCE_MISSING)과 0건 claim에서 continue한다. reportCodes는 고리 밖이라 둘 다 본다.
        RunState st = ran();
        ObjectNode missing = report("기준값 {가}보다 {나} {나.방향}.");
        ((ObjectNode) missing.get("value_claims").get(1)).put("evidence", "매물.없는칸").put("source", "계산");
        List<String> c = codes(missing, st);
        assertEquals(List.of("EVIDENCE_MISSING", "SOURCE"), c);
        ObjectNode zero = report("기준값 {가}보다 {나} {나.방향}. 거래는 {라}입니다.");
        ((ArrayNode) zero.get("value_claims")).addObject().put("slot", "라").put("value", 0).put("unit", "건").put("source", "계산").put("evidence", "S1.표본수");
        List<String> z = codes(zero, st);
        assertEquals("ZERO_EVIDENCE", z.get(0));
        assertEquals("SOURCE", z.get(z.size() - 1));
        assertEquals(List.of("value_claims[2] SOURCE"), Checker.reportCodes(Report.parse(zero)).stream().map(x -> x.where() + " " + x.code()).toList());
    }

    @Test
    void numeralDictionaryV0() {
        assertEquals(List.of("두 배", "세 곳", "삼십평", "삼 개월", "열 건"), Numerals.find("두 배 세 곳 삼십평 삼 개월 열 건"));
        assertEquals(List.of("석 달", "넉 달"), Numerals.find("최근 석 달과 넉 달"));
        assertTrue(Numerals.find("이 곳은 사건이 많다. 단위는 만원이다. 비교한 곳").isEmpty());
    }
}
