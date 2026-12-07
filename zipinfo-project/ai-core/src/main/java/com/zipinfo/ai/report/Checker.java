package com.zipinfo.ai.report;

import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.num.Q;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.ai.tools.Evidence;
import com.zipinfo.ai.tools.RunState;
import com.zipinfo.ai.tools.StatsCall;
import com.zipinfo.ai.tools.ToolSpecs;
import com.zipinfo.ai.tools.Tools;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 대조 코드 v3(설계안 7.5, 순서 11b-2 설계 b판 5.3, 순서 11d, 순서 12). ④(막음)와 기록 전용 검사기(모든 판)가 같은 코드를 쓴다. 걸린 것을 모두 차례대로 낸다.
 * ④는 첫째 것의 처방 한 줄만 돌려준다. 범위를 옳게 골랐는지, 꼭 있어야 할 claim이 있는지는 보지 않는다(채점의 몫).
 * <ul>
 * <li>claim과 원래 글(그리기 전 text)을 본다: SLOT_DUP·SLOT_RESERVED, 근거·값·기준·기간·표본·잠정, TEXT_FORM, NUMERAL(수사 v1),
 *     PERIOD_WORD(받지 않는 기간 말, periodOk), PLACEHOLDER, PLACEHOLDER_FORM, DIRECTION, DIRECTION_PLACE, DIFF_HIDDEN.</li>
 * <li>그린 글을 본다(KoText.check): BRACE, UNIT_NO_VALUE, GARBLED, QMARK, REGISTER, FORMAT. 로마자는 매물 칸과 질문 글의 것을 받는다.</li>
 * <li>제출 하나만 본다(reportCodes, 검사기 v3): FORBIDDEN, LITERAL_DIRECTION, SOURCE. 맨 뒤에 붙인다.</li>
 * </ul>
 * v1에서 바뀐 것 둘(순서 11d). 어느 판인지는 하네스 설정 version이 정한다(v2 = 검사기 v2, experiment/prep score.checker_of).
 * <ul>
 * <li>PERIOD_WORD: 잠정 기간 말도 받는다. 길이가 창의 잠정 길이(Window.provMonths, 재생 창은 두 달)이고, 그 문장(자리표시자를 빈칸으로 바꾼 글을
 *     . ! ? 줄바꿈으로 나눈 조각)에 "잠정"이 있고, 기간이 창 값의 잠정 달(provFrom~provTo)에 걸친 통계 claim이 있으면 받는다.</li>
 * <li>DIRECTION_PLACE(새 코드): 방향 자리 바로 뒤 말이 갈래 표(afterKind)에 없다. 빈칸·탭 뒤의 문장부호는 끝으로 본다.</li>
 * </ul>
 * v2에서 바뀐 것(순서 12, 검사기 v3 = 하네스 설정 version v3): 채점의 답 전체 코드 셋을 같은 뜻으로 내서 ④가 막는다(reportCodes).
 * 셋은 채점(experiment/prep score.report_codes)이 먼저 정해 써 왔으므로, 여기서 그 셈을 그대로 따른다.
 */
public final class Checker {
    static final Pattern PLACEHOLDER = KoText.PLACEHOLDER;
    static final Pattern TEXT = Pattern.compile(ToolSpecs.TEXT_PATTERN);
    static final Q MANWON = Q.of(10000);
    /** 방향 자리 바로 뒤 말의 갈래(순서 11b 설계 4판 5.2 표, experiment/prep/numerals.py after_kind와 같다). */
    static final String END_MARKS = ".,!?·()~-\n\r";
    static final List<String> AFTER_WORDS = List.of("입니다", "이다", "이고", "이며");
    static final String NOT_IN_TABLE = "표에 없음";
    private static final String SENTENCE_ENDS = ".!?\n";
    /**
     * 파이썬 공백 29자(str.isspace, re의 \s, str.split()이 모두 이 묶음이다). 검사기 v3의 세 코드(reportCodes)만 쓴다.
     * 세 코드는 채점이 먼저 정해 써 왔고 옮기는 쪽이 원래 쪽을 따른다(11c·11d를 다시 매겨도 바이트가 같다). 쓰지 않는 말 사이에 NBSP를 끼워도 걸린다.
     * v1·v2 코드는 그대로 자바 \s 6자(NumeralsV1·KoText)와 String.strip(Character.isWhitespace 25자, 근거 ID)를 쓴다. 둘을 섞지 않는다.
     */
    static final String PY_SPACE = "\t\n\u000B\f\r\u001C\u001D\u001E\u001F \u0085\u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A"
            + "\u2028\u2029\u202F\u205F\u3000";
    /** 근거 ID 앞머리 꼴(score.py P_LISTING·P_S·P_CALC). lookingAt으로 앞머리만 맞춘다(S1.중앙값도 S1이다). */
    static final Pattern ID_LISTING = Pattern.compile("매물\\.");
    static final Pattern ID_STATS = Pattern.compile("S[1-9][0-9]*\\.");
    static final Pattern ID_CALC = Pattern.compile("[CRA][1-9][0-9]*\\.");
    /** 방향 말의 문장 가름(score.py SENTENCE_END)과 어디서나 세는 말(긴 말부터, score.direction과 같은 차례). */
    static final Pattern SENTENCE_END = Pattern.compile("[.?!\n]");
    static final Pattern DIRECTION_WORD = Pattern.compile(RuleWords.DIRECTION_WORDS.stream()
            .sorted((a, b) -> Integer.compare(b.length(), a.length())).map(Pattern::quote).collect(Collectors.joining("|")));

    private Checker() {}

    /** 대조. data에서 유효성 표(ZERO_INVALID)와 창 값(잠정 달, 실제 자료 층 1-②)을 쓴다. */
    public static List<Finding> check(Report r, RunState st, DataSet data, String rendered) {
        ValidityTable validity = data.validity();
        Window window = data.window();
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
            anyProv |= window.provisional(c.start(), c.end());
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
            boolean prov = window.provisional(c.start(), c.end());
            if (c.provisional() != prov) {
                out.add(new Finding(w, "PROVISIONAL", provisionalLine(prov, window)));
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
            } else if (!periodOk(h, blanked, lengths, anyProv, window.provMonths())) {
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
        // 검사기 v3(순서 12): 고리 밖에서 늘 부르고 맨 뒤에 붙인다. 그래서 v2 코드가 함께 든 제출에서 ④의 첫 처방이 11d와 같다.
        out.addAll(reportCodes(r));
        return out;
    }

    /**
     * 검사기 v3(순서 12): 제출 하나(Report)만 보고 채점의 답 전체 코드 셋(score.report_codes)을 같은 뜻으로 낸다. 정답·도구 결과는 보지 않는다.
     * check()가 다른 코드 뒤에 붙이고, 하네스 recheck가 기록의 모든 제출에 건다. 코드마다 많아야 하나다.
     * <ol>
     * <li>원래 글을 NFC로 맞추고 자리표시자(KoText.PLACEHOLDER)를 빈칸 하나로 바꾼다(비운 글). context claim 글은 비우지 않는다.</li>
     * <li>FORBIDDEN: 비운 글과 context claim 글을 squeeze(NFC 뒤 PY_SPACE를 모두 뺌)해, squeeze한 K10의 쓰지 않는 말을 찾는다.</li>
     * <li>LITERAL_DIRECTION: 비운 글(squeeze하지 않음)에 방향 말이 있다(literal).</li>
     * <li>SOURCE: value claim 차례로, 근거 ID를 NFC로 맞추고 strip한 앞머리 꼴로 바랄 source를 정해(매물. → 매물, S?. → 국토부 실거래가,
     *     C?·R?·A?. → 계산) 다른 첫 claim 하나.</li>
     * </ol>
     */
    public static List<Finding> reportCodes(Report r) {
        List<Finding> out = new ArrayList<>();
        String body = PLACEHOLDER.matcher(nfc(r.text())).replaceAll(" ");
        List<String> look = new ArrayList<>();
        List<String> where = new ArrayList<>();
        look.add(squeeze(body));
        where.add("text");
        for (int i = 0; i < r.contexts().size(); i++) {
            look.add(squeeze(r.contexts().get(i).text()));
            where.add("context_claims[" + i + "]");
        }
        forbidden:
        for (int i = 0; i < look.size(); i++) {
            for (String w : RuleWords.FORBIDDEN) {
                if (look.get(i).contains(squeeze(w))) {
                    out.add(new Finding(where.get(i), "FORBIDDEN", "카드 K10의 쓰지 않는 말을 썼다: " + w + ". 그 말을 빼고 다시 쓴다"));
                    break forbidden;
                }
            }
        }
        String word = literal(body);
        if (word != null) {
            out.add(new Finding("text", "LITERAL_DIRECTION", "방향을 글로 직접 썼다: " + word + ". 그 말을 빼고, 방향은 차이 claim의 {이름.방향}으로만 쓴다"));
        }
        for (int i = 0; i < r.values().size(); i++) {
            Report.ValueClaim c = r.values().get(i);
            String e = nfc(c.evidence()).strip();
            String want = ID_LISTING.matcher(e).lookingAt() ? "매물" : ID_STATS.matcher(e).lookingAt() ? "국토부 실거래가"
                    : ID_CALC.matcher(e).lookingAt() ? "계산" : null;
            if (want != null && !want.equals(c.source())) {
                out.add(new Finding("value_claims[" + i + "]", "SOURCE", "source가 근거 꼴과 다르다. 근거 " + e + "의 source: " + want));
                break;
            }
        }
        return out;
    }

    /**
     * 방향 말(score.direction과 같은 셈). text는 비운 글이다. 걸린 말(어디서나 세는 말이면 그 말, 높·낮이면 그 어절)을, 없으면 null을 돌려준다.
     * 어디서나 세는 말은 긴 말부터 맞춘다. 높·낮은 문장(SENTENCE_END로 가른 조각)마다 PY_SPACE로 어절을 가르고, 세 조건을 모두 채울 때만 센다.
     */
    static String literal(String text) {
        Matcher m = DIRECTION_WORD.matcher(text);
        if (m.find()) {
            return m.group();
        }
        for (String sent : SENTENCE_END.split(text, -1)) {
            List<String> toks = pySplit(sent);
            List<Integer> spans = new ArrayList<>();
            int pos = 0;
            for (String t : toks) {
                int at = sent.indexOf(t, pos);
                spans.add(at);
                pos = at + t.length();
            }
            for (int i = 0; i < toks.size(); i++) {
                String t = toks.get(i);
                for (int k = 0; k < t.length(); k++) {
                    if (!RuleWords.HIGH_LOW_CHARS.contains(String.valueOf(t.charAt(k)))) {
                        continue;
                    }
                    String before = sent.substring(0, spans.get(i) + k);
                    String window = String.join(" ", toks.subList(Math.max(0, i - RuleWords.WINDOW), i + 1));
                    boolean marker = RuleWords.MARKERS.stream().anyMatch(before::contains);
                    boolean excepted = RuleWords.EXCEPT.stream().anyMatch(window::contains);
                    boolean floor = !RuleWords.NEXT_NOT.isEmpty() && i + 1 < toks.size() && toks.get(i + 1).startsWith(RuleWords.NEXT_NOT);
                    if (marker && !excepted && !floor) {
                        return t;
                    }
                }
            }
        }
        return null;
    }

    static String nfc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    /** score.squeeze: NFC로 맞추고 PY_SPACE를 모두 뺀다. */
    static String squeeze(String s) {
        String n = nfc(s);
        StringBuilder b = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            if (PY_SPACE.indexOf(n.charAt(i)) < 0) {
                b.append(n.charAt(i));
            }
        }
        return b.toString();
    }

    /** 파이썬 str.split(): PY_SPACE로 가르고 빈 토막은 버린다. */
    static List<String> pySplit(String s) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            while (i < s.length() && PY_SPACE.indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            int j = i;
            while (j < s.length() && PY_SPACE.indexOf(s.charAt(j)) < 0) {
                j++;
            }
            if (j > i) {
                out.add(s.substring(i, j));
            }
            i = j;
        }
        return out;
    }

    /**
     * PROVISIONAL 처방 글(④가 막으면 첫 처방으로 모델에 간다). 잠정 달은 창 값에서 받아 모두 적는다(실제 자료 층 1-②, 자바 묶음).
     * 잠정이면 달을 "나"로 잇고, 아니면 "·"로 잇는다. 조사는 숫자의 끝소리(KoText.endSound: 숫자는 영·일·이·삼·사·오·육·칠·팔·구로 읽음)로 고른다.
     * 받침이 없으면 나·가, 있으면 이나·이다. 재생 창(두 달)이면 "기간에 202609나 202610이 들면 잠정이다"와
     * "기간에 202609·202610이 없으면 잠정이 아니다"로 전과 같다. 세 달이면 가운데 달도 적는다("기간에 202609나 202610이나 202611이 들면 잠정이다").
     */
    static String provisionalLine(boolean prov, Window window) {
        List<String> ms = Tools.months(window.provFrom(), window.provTo());
        String last = ms.get(ms.size() - 1);
        String end = vowelEnd(last) ? "가" : "이";
        if (!prov) {
            return "기간에 " + String.join("·", ms) + end + " 없으면 잠정이 아니다";
        }
        StringBuilder b = new StringBuilder("기간에 ");
        for (String m : ms.subList(0, ms.size() - 1)) {
            b.append(m).append(vowelEnd(m) ? "나" : "이나").append(' ');
        }
        return b.append(last).append(end).append(" 들면 잠정이다").toString();
    }

    private static boolean vowelEnd(String s) {
        return KoText.endSound(s) == 'v';
    }

    /**
     * 기간 말이 받아지는가(검사기 v2): 길이를 셀 수 있고, 같은 길이의 통계 claim이 있거나 잠정 기간 말이다
     * (길이가 창의 잠정 길이 provMonths, 그 문장에 "잠정", 잠정 달에 걸친 통계 claim이 있음 = anyProv). blanked는 자리표시자를 빈칸으로 바꾼 글이다.
     */
    static boolean periodOk(NumeralsV1.Hit h, String blanked, Set<Integer> lengths, boolean anyProv, int provMonths) {
        if (h.months() == null) {
            return false;
        }
        if (lengths.contains(h.months())) {
            return true;
        }
        return h.months() == provMonths && anyProv && sentenceAt(blanked, h.start()).contains("잠정");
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
