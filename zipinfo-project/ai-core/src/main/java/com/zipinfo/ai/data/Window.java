package com.zipinfo.ai.data;

import java.time.YearMonth;
import java.util.regex.Pattern;

/**
 * 창 값(실제 자료 층 1-②, 잠정 길이는 자바 묶음): 자료가 덮는 계약 달의 첫 달과 마지막 달(YYYYMM)과 잠정 길이(마지막 몇 달).
 * 날짜에 묶인 자리가 모두 이 값 하나를 쓴다.
 * <ul>
 * <li>도구 trade_stats와 ②: 창 밖 달은 SNAPSHOT_MISS로 돌려주고, ②는 판정하지 않는다(covers).</li>
 * <li>검사기: 통계 claim의 잠정(provisional), 잠정 기간 말(periodOk의 길이 provMonths), PROVISIONAL 처방 글.</li>
 * <li>법정동 이력: 그 안에 있었던 법정동만 센다(historyStart~historyEnd, 날 단위).</li>
 * <li>모델에 가는 두 글: trade_stats 설명의 계약 월(ToolSpecs.all)과 PROVISIONAL 처방(Checker).</li>
 * </ul>
 * 잠정은 마지막 provMonths달이다. 길이는 창마다의 값이고 기본값이 없다(길이를 빠뜨려 두 달이 조용히 들어가는 일을 막는다).
 * 재생 자료의 창 DataFiles.WINDOW_V1은 두 달이다. 얼린 자료 판(v2부터)은 창 파일의 길이, ai-data의 판은 규칙 값(VersionWindow.PROV_MONTHS)이다.
 * 파이썬 prep.window.Window와 같은 규칙이다. 달은 글자 차례로 견준다(YYYYMM이라 달 차례와 같다).
 */
public record Window(String first, String last, int provMonths) {
    private static final Pattern MONTH = Pattern.compile("[0-9]{4}(0[1-9]|1[0-2])");

    public Window {
        if (first == null || last == null || !MONTH.matcher(first).matches() || !MONTH.matcher(last).matches()) {
            throw new IllegalArgumentException("창 값의 달은 YYYYMM 꼴이다: " + first + "~" + last);
        }
        if (provMonths < 1) {
            throw new IllegalArgumentException("잠정 길이는 1 이상이다: " + provMonths);
        }
        if (index(last) - index(first) + 1 < provMonths) {
            throw new IllegalArgumentException("창 값은 첫 달이 마지막 달보다 앞이고 잠정 " + provMonths + "달을 담아야 한다: " + first + "~" + last);
        }
    }

    private static int index(String ym) {
        return Integer.parseInt(ym.substring(0, 4)) * 12 + Integer.parseInt(ym.substring(4)) - 1;
    }

    private static String month(int index) {
        return String.format("%04d%02d", index / 12, index % 12 + 1);
    }

    /** 창 안의 달인가(first ≤ ym ≤ last, 글자 차례). */
    public boolean covers(String ym) {
        return ym.compareTo(first) >= 0 && ym.compareTo(last) <= 0;
    }

    /** 잠정 첫 달: 마지막 달의 provMonths − 1달 앞. */
    public String provFrom() {
        return month(index(last) - (provMonths - 1));
    }

    /** 잠정 끝 달: 마지막 달. */
    public String provTo() {
        return last;
    }

    /** 기간(start~end)이 잠정 달에 걸치는가(글자 차례): start ≤ provTo 그리고 end ≥ provFrom. */
    public boolean provisional(String start, String end) {
        return start.compareTo(provTo()) <= 0 && end.compareTo(provFrom()) >= 0;
    }

    /** 법정동 이력 창의 첫날(YYYYMMDD): 첫 달 1일. */
    public String historyStart() {
        return first + "01";
    }

    /** 법정동 이력 창의 끝날(YYYYMMDD): 마지막 달의 마지막 날. */
    public String historyEnd() {
        YearMonth m = YearMonth.of(Integer.parseInt(last.substring(0, 4)), Integer.parseInt(last.substring(4)));
        return last + String.format("%02d", m.lengthOfMonth());
    }
}
