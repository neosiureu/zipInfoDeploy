package com.zipinfo.ai.report;

import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.num.Q;
import com.zipinfo.ai.tools.Evidence;
import com.zipinfo.ai.tools.RunState;
import com.zipinfo.ai.tools.StatsCall;
import com.zipinfo.ai.tools.ToolSpecs;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 대조 코드 v2(설계안 7.5, 순서 11b-2 설계 b판 5.3, 순서 11d). ④(막음)와 기록 전용 검사기(모든 판)가 같은 코드를 쓴다. 걸린 것을 모두 차례대로 낸다.
 * ④는 첫째 것의 처방 한 줄만 돌려준다. 범위를 옳게 골랐는지, 꼭 있어야 할 claim이 있는지는 보지 않는다(채점의 몫).
 * <ul>
 * <li>claim과 원래 글(그리기 전 text)을 본다: SLOT_DUP·SLOT_RESERVED, 근거·값·기준·기간·표본·잠정, TEXT_FORM, NUMERAL(수사 v1),
 *     PERIOD_WORD(받지 않는 기간 말, periodOk), PLACEHOLDER, PLACEHOLDER_FORM, DIRECTION, DIRECTION_PLACE, DIFF_HIDDEN.</li>
 * <li>그린 글을 본다(KoText.check): BRACE, UNIT_NO_VALUE, GARBLED, QMARK, REGISTER, FORMAT. 로마자는 매물 칸과 질문 글의 것을 받는다.</li>
 * </ul>
 * v1에서 바뀐 것 둘(순서 11d). 어느 판인지는 하네스 설정 version이 정한다(v2 = 검사기 v2, experiment/prep score.checker_of).
 * <ul>
 * <li>PERIOD_WORD: 잠정 두 달 말도 받는다. 길이가 PROV_MONTHS(2)이고, 그 문장(자리표시자를 빈칸으로 바꾼 글을 . ! ? 줄바꿈으로 나눈 조각)에
 *     "잠정"이 있고, 기간이 잠정 달(PROV_FROM~PROV_TO)에 걸친 통계 claim이 있으면 받는다.</li>
 * <li>DIRECTION_PLACE(새 코드): 방향 자리 바로 뒤 말이 갈래 표(afterKind)에 없다. 빈칸·탭 뒤의 문장부호는 끝으로 본다.</li>
 * </ul>
 */
public final class Checker {
    static final Pattern PLACEHOLDER = KoText.PLACEHOLDER;
    static final Pattern TEXT = Pattern.compile(ToolSpecs.TEXT_PATTERN);
    static final Q MANWON = Q.of(10000);
    /** 잠정 달(이 자료의 끝 두 달)과 그 길이. 통계 claim의 PROVISIONAL과 잠정 두 달 말(periodOk)이 같이 쓴다. */
    static final String PROV_FROM = "202609";
    static final String PROV_TO = "202610";
    static final int PROV_MONTHS = 2;
    /** 방향 자리 바로 뒤 말의 갈래(순서 11b 설계 4판 5.2 표, experiment/prep/numerals.py after_kind와 같다). */
    static final String END_MARKS = ".,!?·()~-\n\r";
    static final List<String> AFTER_WORDS = List.of("입니다", "이다", "이고", "이며");
    static final String NOT_IN_TABLE = "표에 없음";
    private static final String SENTENCE_ENDS = ".!?\n";

    private Checker() {}

    public static List<Finding> check(Report r, RunState st, ValidityTable validity, String rendered) {
        List<Finding> out = new ArrayList<>();
        Set<String> slots = new HashSet<>();
        Set<String> diffSlots = new LinkedHashSet<>();
        Set<Integer> lengths = new HashSet<>();
        boolean anyProv = false;
        // 같은 slot을 두 claim에 쓰면 그린 값·방향이 갈린다(상대 3a 검토 3). 모든 판에서 기록하고 ④ 판은 거절한다.
        Set<String> seenSlot = new HashSet<>();
        for (String slot : allSlots(r)) {
            if (!seenSlot.add(slot)) {
                out.add(new Finding("slot", "SLOT_DUP", "자리표시자 이름 " + slot + "를 두 claim에 썼다. claim마다 다른 이름을 쓴다"));
            }
            if (slot.equals(KoText.NAME_SLOT)) {
                out.add(new Finding("slot", "SLOT_RESERVED", "자리표시자 이름 매물명은 매물 이름 자리라 claim에 쓰지 않는다"));
            }
        }
        for (int i = 0; i < r.stats().size(); i++) {
            Report.StatClaim c = r.stats().get(i);
            String w = "stat_claims[" + i + "]";
            slots.add(c.slot());
            Integer n = NumeralsV1.monthsOf(c.start(), c.end());
            if (n != null) {
                lengths.add(n);
            }
            anyProv |= prov(c.start(), c.end());
            Evidence e = st.find(c.evidence());
            if (e == null) {
                out.add(new Finding(w, "EVIDENCE_MISSING", "근거 ID " + c.evidence() + "는 이 실행의 도구 결과나 매물에 없다"));
                continue;
            }
            if (e.kind() == Evidence.Kind.C_DIFF) {
                diffSlots.add(c.slot());
            }
            if (!e.kind().fromTradeStats()) {
                out.add(new Finding(w, "NOT_STATS", "통계 claim의 근거는 trade_stats 결과(S?)여야 한다"));
                continue;
            }
            StatsCall call = e.stats();
            // "거래 없음"(값 0, 단위 건)은 claim 종류와 상관없이 같은 검사를 한다(7.5, 상대 3a 검토 4).
            if (c.value().signum() == 0 && c.unit().equals("건")) {
                if (e.kind() != Evidence.Kind.S_SAMPLE || e.value().signum() != 0) {
                    out.add(new Finding(w, "ZERO_EVIDENCE", "거래 없음의 근거는 표본 수가 0인 trade_stats 결과(S?.표본수)여야 한다"));
                } else if (!allValid(call, st, validity)) {
                    out.add(new Finding(w, "ZERO_INVALID", "그 0건은 이 매물 지역에 맞지 않는 코드에서 나왔다"));
                }
            }
            if (e.value() == null) {
                out.add(new Finding(w, "NO_VALUE", "근거 " + e.id() + "에는 값이 없다(표본 0건)"));
            } else if (!sameValue(c.value(), c.unit(), e)) {
                out.add(new Finding(w, "VALUE", "값·단위가 근거 " + e.id() + "(" + e.value().toDecimal(0) + e.unit() + ")와 다르다"));
            }
            if (!c.basis().equals(call.scope())) {
                out.add(new Finding(w, "BASIS", "비교 기준은 근거 부르기의 것(" + call.scope() + ")이어야 한다"));
            }
            if (!c.start().equals(call.start()) || !c.end().equals(call.end())) {
                out.add(new Finding(w, "PERIOD", "기간은 근거 부르기의 것(" + call.start() + "~" + call.end() + ")이어야 한다"));
            }
            if (c.sample() != call.sample()) {
                out.add(new Finding(w, "SAMPLE", "표본 수는 근거 부르기의 것(" + call.sample() + "건)이어야 한다"));
            }
            boolean prov = prov(c.start(), c.end());
            if (c.provisional() != prov) {
                out.add(new Finding(w, "PROVISIONAL", prov ? "기간에 202609나 202610이 들면 잠정이다" : "기간에 202609·202610이 없으면 잠정이 아니다"));
            }
        }
        for (int i = 0; i < r.values().size(); i++) {
            Report.ValueClaim c = r.values().get(i);
            String w = "value_claims[" + i + "]";
            slots.add(c.slot());
            Evidence e = st.find(c.evidence());
            if (e == null) {
                out.add(new Finding(w, "EVIDENCE_MISSING", "근거 ID " + c.evidence() + "는 이 실행의 도구 결과나 매물에 없다"));
                continue;
            }
            if (e.kind() == Evidence.Kind.C_DIFF) {
                diffSlots.add(c.slot());
            }
            boolean noTrade = c.value().signum() == 0 && c.unit().equals("건");
            if (noTrade) {
                if (e.kind() != Evidence.Kind.S_SAMPLE || e.value().signum() != 0) {
                    out.add(new Finding(w, "ZERO_EVIDENCE", "거래 없음의 근거는 표본 수가 0인 trade_stats 결과(S?.표본수)여야 한다"));
                } else if (!allValid(e.stats(), st, validity)) {
                    out.add(new Finding(w, "ZERO_INVALID", "그 0건은 이 매물 지역에 맞지 않는 코드에서 나왔다"));
                }
                continue;
            }
            if (e.value() == null) {
                out.add(new Finding(w, "NO_VALUE", "근거 " + e.id() + "에는 값이 없다"));
            } else if (!sameValue(c.value(), c.unit(), e)) {
                out.add(new Finding(w, "VALUE", "값·단위가 근거 " + e.id() + "와 다르다"));
            }
        }
        for (int i = 0; i < r.contexts().size(); i++) {
            Report.ContextClaim c = r.contexts().get(i);
            if (st.find(c.evidence()) == null) {
                out.add(new Finding("context_claims[" + i + "]", "EVIDENCE_MISSING", "근거 ID " + c.evidence() + "는 이 실행의 도구 결과나 매물에 없다"));
            }
            if (!TEXT.matcher(c.text()).matches()) {
                out.add(new Finding("context_claims[" + i + "]", "TEXT_FORM", "문맥 claim 글에는 숫자나 허용되지 않은 글자를 쓰지 않는다"));
            }
        }
        if (!TEXT.matcher(r.text()).matches()) {
            out.add(new Finding("text", "TEXT_FORM", "답 글에는 숫자나 허용되지 않은 글자를 쓰지 않는다"));
        }
        String blanked = PLACEHOLDER.matcher(r.text()).replaceAll(" ");
        for (NumeralsV1.Hit h : NumeralsV1.scan(blanked)) {
            if (!h.period()) {
                out.add(new Finding("text", "NUMERAL", "답 글에 수를 낱말로 쓰지 않는다(" + h.word() + "). 값은 자리표시자와 claim으로 쓴다"));
            } else if (!periodOk(h, blanked, lengths, anyProv)) {
                out.add(new Finding("text", "PERIOD_WORD", "기간 말(" + h.word() + ")의 길이가 통계 claim의 기간과 다르다. 기간 말을 빼거나 claim 기간과 같게 쓴다"));
            }
        }
        Set<String> valueSlotsInText = new HashSet<>();
        Matcher m = PLACEHOLDER.matcher(r.text());
        while (m.find()) {
            String slot = m.group(1);
            if (slot.equals(KoText.NAME_SLOT) && m.group(2) == null) {
                continue;
            }
            if (m.group(2) == null) {
                valueSlotsInText.add(slot);
            }
            if (!slots.contains(slot)) {
                out.add(new Finding("text", "PLACEHOLDER", "자리표시자 {" + slot + "}의 claim이 없다"));
            } else if (m.group(2) != null && !diffSlots.contains(slot)) {
                out.add(new Finding("text", "DIRECTION", "{" + slot + ".방향}은 근거가 차이(C?.차이)인 claim에만 쓴다"));
            }
            if (m.group(2) != null && afterKind(r.text().substring(m.end())).equals(NOT_IN_TABLE)) {
                out.add(new Finding("text", "DIRECTION_PLACE", "{" + slot + ".방향} 바로 뒤에 다음 말을 이어 썼다. 방향 자리 뒤에서 마침표로 문장을 끝내고 새 문장을 시작한다"));
            }
        }
        String rest = PLACEHOLDER.matcher(r.text()).replaceAll("");
        if (rest.indexOf('{') >= 0 || rest.indexOf('}') >= 0) {
            out.add(new Finding("text", "PLACEHOLDER_FORM", "자리표시자 꼴이 틀렸다. {이름}의 이름은 한글 1~6자이고 방향은 {이름.방향}으로 쓴다"));
        }
        for (String slot : diffSlots) {
            if (!valueSlotsInText.contains(slot)) {
                out.add(new Finding("text", "DIFF_HIDDEN", "차이 claim {" + slot + "}의 크기를 글에 쓰지 않았다. 차이는 {" + slot + "}로 글에 쓴다"));
            }
        }
        Map<String, String> f = st.listing().fields();
        for (KoText.Hit h : KoText.check(rendered, KoText.latinWords(f.get("stockName"), f.get("stockAddress"), st.question()))) {
            out.add(new Finding("answer", h.code(), h.prescription()));
        }
        return out;
    }

    /** 기간이 잠정 달에 걸치는가(글자 차례로 견준다). */
    static boolean prov(String start, String end) {
        return start.compareTo(PROV_TO) <= 0 && end.compareTo(PROV_FROM) >= 0;
    }

    /**
     * 기간 말이 받아지는가(검사기 v2): 길이를 셀 수 있고, 같은 길이의 통계 claim이 있거나 잠정 두 달 말이다
     * (길이 PROV_MONTHS, 그 문장에 "잠정", 잠정 달에 걸친 통계 claim이 있음). blanked는 자리표시자를 빈칸으로 바꾼 글이다.
     */
    static boolean periodOk(NumeralsV1.Hit h, String blanked, Set<Integer> lengths, boolean anyProv) {
        if (h.months() == null) {
            return false;
        }
        if (lengths.contains(h.months())) {
            return true;
        }
        return h.months() == PROV_MONTHS && anyProv && sentenceAt(blanked, h.start()).contains("잠정");
    }

    /** text에서 at 자리가 든 문장: 앞뒤의 가장 가까운 . ! ? 줄바꿈 사이(그 글자는 빼고). */
    static String sentenceAt(String text, int at) {
        int a = 0;
        for (int i = at - 1; i >= 0; i--) {
            if (SENTENCE_ENDS.indexOf(text.charAt(i)) >= 0) {
                a = i + 1;
                break;
            }
        }
        int b = text.length();
        for (int i = at; i < text.length(); i++) {
            if (SENTENCE_ENDS.indexOf(text.charAt(i)) >= 0) {
                b = i;
                break;
            }
        }
        return text.substring(a, b);
    }

    /**
     * 방향 자리 바로 뒤 글의 갈래(5.2 표, numerals.py after_kind의 v2): 빈칸·탭을 건너뛴 첫 글자가 없거나 END_MARKS면 "문장부호·끝",
     * 아니면 입니다·이다·이고·이며, (빈칸)편, 고, 그 밖은 "표에 없음".
     */
    static String afterKind(String rest) {
        int i = 0;
        while (i < rest.length() && (rest.charAt(i) == ' ' || rest.charAt(i) == '\t')) {
            i++;
        }
        if (i == rest.length() || END_MARKS.indexOf(rest.charAt(i)) >= 0) {
            return "문장부호·끝";
        }
        for (String w : AFTER_WORDS) {
            if (rest.startsWith(w)) {
                return w;
            }
        }
        if (rest.startsWith(" 편") || rest.startsWith("편")) {
            return "편";
        }
        if (rest.startsWith("고")) {
            return "고";
        }
        return NOT_IN_TABLE;
    }

    static List<String> allSlots(Report r) {
        List<String> s = new ArrayList<>();
        r.stats().forEach(c -> s.add(c.slot()));
        r.values().forEach(c -> s.add(c.slot()));
        return s;
    }

    /** 단위 환산을 넣어 값이 같은지: 만원↔원은 정확히, ㎡↔평은 근거가 A?일 때만(그 값과 같아야 한다). */
    static boolean sameValue(Q v, String unit, Evidence e) {
        if (unit.equals(e.unit())) {
            return v.equals(e.value());
        }
        if (unit.equals("원") && e.unit().equals("만원")) {
            return v.equals(e.value().mul(MANWON));
        }
        if (unit.equals("만원") && e.unit().equals("원")) {
            return v.mul(MANWON).equals(e.value());
        }
        return false;
    }

    static boolean allValid(StatsCall call, RunState st, ValidityTable validity) {
        String area = st.meta().area();
        for (String ym : call.months()) {
            if (!validity.judge(area, call.api(), ym, call.code()).valid()) {
                return false;
            }
        }
        return true;
    }
}
