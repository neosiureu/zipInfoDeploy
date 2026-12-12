package com.zipinfo.service.input;

import com.zipinfo.service.Kind;
import com.zipinfo.service.Refusal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 받는 값과 아홉 칸(7-1 설계 g판 4.1). 백엔드가 DB 값을 글로 넘기면(SQL의 TO_CHAR) 실험의 꼴로 맞추고, 꼴이 다르면 모델을 부르지 않는다.
 * <ul>
 * <li>종류(stockForm): 1·2·3이다. 다른 숫자면 셋 밖의 종류라 {@link Kind#OUT_OF_SCOPE}, 숫자가 아니면 {@link Kind#INPUT_SHAPE}다.</li>
 * <li>거래(stockType): 0 매매, 1 전세, 2 월세</li>
 * <li>가격(stockSellPrice): 0으로 시작하지 않는 정수 글. 거래마다 자릿수 지킴(실험 범위에서 한 자리씩 넓힘):
 *     매매 7~11, 전세 8~10, 월세 보증금 6~10</li>
 * <li>월세(stockFeeMonth): 월세면 5~8자리 양의 정수. 매매·전세면 없음·빈 글·0을 모두 {@code 0}으로 넘기고, 다른 값이면 막는다(실험에 없던 꼴).</li>
 * <li>면적(exclusiveArea): 양의 정수 글. 소수면 막는다. 사이트는 저장하기 전에 정수로 자른다.</li>
 * <li>층(currentFloor): 1 이상 정수 글. 0층·지하는 막는다.</li>
 * <li>날짜(useApprovalDate): {@code YYYY-MM-DD}이고 있는 날짜여야 한다.</li>
 * <li>근거 넷은 prep {@code model_input}과 같다: 매물.가격·월세·면적·층 = 위 글의 정수</li>
 * <li>1만 원의 배수인지는 보지 않는다. 앞뒤 빈칸도 떼지 않는다(TO_CHAR는 빈칸을 넣지 않는다).</li>
 * </ul>
 * 이 클래스는 부르는 일이 없다. 그래서 주소 API를 부르기 전에 이 지킴을 모두 지난다({@link Intake}).
 */
public final class Fields {
    private static final Pattern POSITIVE = Pattern.compile("[1-9][0-9]*");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern DATE_FORM = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private Fields() {}

    /** 지킴을 지난 칸들. 주소는 아직 받은 글 그대로다(4.2가 다시 만든다). */
    public record Checked(String name, String rawAddress, String form, String type, String price, String fee, String area,
            String floor, String date) {

        /** 거래 갈래: 0 매매, 1 전세, 2 월세(ai-core Listing.deal과 같다). */
        public String deal() {
            return switch (type) {
                case "0" -> "매매";
                case "1" -> "전세";
                case "2" -> "월세";
                default -> throw new IllegalStateException("stockType 값");
            };
        }

        /** 글 없이: 종류와 거래만(이름·주소·수는 넣지 않는다). */
        @Override
        public String toString() {
            return "Checked[종류=" + form + ", 거래=" + deal() + "]";
        }

        /** 근거 넷(prep model_input의 EVIDENCE 차례). */
        public Map<String, Long> evidence() {
            Map<String, Long> ev = new LinkedHashMap<>();
            ev.put("매물.가격", Long.parseLong(price));
            ev.put("매물.월세", Long.parseLong(fee));
            ev.put("매물.면적", Long.parseLong(area));
            ev.put("매물.층", Long.parseLong(floor));
            return ev;
        }
    }

    /** 받은 칸(값이 null이거나 칸이 없으면 빈 글로 본다)을 지킨다. */
    public static Checked check(Map<String, String> in) throws Refusal {
        String form = text(in, "stockForm");
        if (!form.equals("1") && !form.equals("2") && !form.equals("3")) {
            throw DIGITS.matcher(form).matches()
                    ? Refusal.of(Kind.OUT_OF_SCOPE, "셋 밖의 매물 종류")
                    : shape("종류 꼴");
        }
        String type = text(in, "stockType");
        if (!type.equals("0") && !type.equals("1") && !type.equals("2")) {
            throw shape("거래 꼴");
        }
        String name = Names.clean(in.get("stockName"));

        String price = text(in, "stockSellPrice");
        String fee = text(in, "stockFeeMonth");
        switch (type) {
            case "0" -> digits(price, 7, 11, "매매 가격 자릿수");
            case "1" -> digits(price, 8, 10, "전세 가격 자릿수");
            default -> digits(price, 6, 10, "월세 보증금 자릿수");
        }
        if (type.equals("2")) {
            digits(fee, 5, 8, "월세 자릿수");
        } else if (fee.isEmpty() || fee.equals("0")) {
            fee = "0";
        } else {
            throw shape("매매·전세의 월세 칸");
        }

        String area = text(in, "exclusiveArea");
        if (!POSITIVE.matcher(area).matches() || area.length() > 9) {
            throw shape("면적 꼴");
        }
        String floor = text(in, "currentFloor");
        if (!POSITIVE.matcher(floor).matches() || floor.length() > 9) {
            throw shape("층 꼴");
        }
        String date = text(in, "useApprovalDate");
        if (!DATE_FORM.matcher(date).matches()) {
            throw shape("날짜 꼴");
        }
        try {
            LocalDate.parse(date, DATE);
        } catch (DateTimeParseException e) {
            throw shape("날짜 꼴");
        }
        return new Checked(name, text(in, "stockAddress"), form, type, price, fee, area, floor, date);
    }

    private static void digits(String v, int min, int max, String reason) throws Refusal {
        if (!POSITIVE.matcher(v).matches() || v.length() < min || v.length() > max) {
            throw shape(reason);
        }
    }

    private static String text(Map<String, String> in, String key) {
        String v = in.get(key);
        return v == null ? "" : v;
    }

    private static Refusal shape(String reason) {
        return Refusal.of(Kind.INPUT_SHAPE, reason);
    }
}
