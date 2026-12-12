package com.zipinfo.service.input;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zipinfo.service.BadRequest;
import com.zipinfo.service.Prints;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 질문 고르기(7-1 설계 g판 4.4). 질문은 자유 글이 아니라 잰 틀 문장 가운데서 고른다.
 * <ul>
 * <li>틀 파일: {@code experiment/questions/templates_v0.json}. 읽을 때 지문(줄 끝을 LF로 맞춘 SHA-256)이 {@link #SHA256}과 같아야 한다
 *     (gate3 얼림 글과 하네스 TemplatesCheckTest의 값).</li>
 * <li>유형: 월세는 T1·T2·T3·T4, 매매·전세는 T1·T2·T3·T5다. 거래와 맞지 않거나 모르는 유형은 {@link BadRequest}(400)다.</li>
 * <li>달 수: T3만 받고 1·3·6이어야 한다. 다른 유형에 달 수가 오면 400이다. 해시에 넣는 달 수는 prep {@code period_of}처럼
 *     T3은 받은 달 수, 나머지는 12다.</li>
 * <li>틀 후보: 그 유형의 틀(T3은 틀 글의 기간 말 "최근 N개월"이 그 달 수인 틀)을 파일 차례로 둔 목록</li>
 * <li>틀 고르기: H = SHA-256(UTF-8 {@code 단지 ID|유형|달 수})의 앞 8바이트를 큰 자리부터 읽은 부호 없는 수. 후보 수로 나눈 나머지 번째를 쓴다.
 *     같은 매물은 늘 같은 문장이다.</li>
 * <li>틀 번호({@link Question#index()})는 그 유형 목록 안의 자리(0부터)다. 다시 쓰기 열쇠와 기록에 쓴다.</li>
 * <li>이름 넣기: {@code {이름}}을 다듬은 매물 이름({@link Names})으로 바꾼다. 나온 글은 NFC이고 중괄호가 없어야 한다.</li>
 * </ul>
 */
public final class Questions {
    public static final String SHA256 = "B7605248DE6E8F3E8147BA27275565026B73D56AAC424DFFD192BD0FAA9E32D7";
    public static final String NAME_SLOT = "{이름}";
    static final List<String> TYPES = List.of("T1", "T2", "T3", "T4", "T5");
    static final Map<String, Integer> T3_PERIODS = Map.of("최근 1개월", 1, "최근 3개월", 3, "최근 6개월", 6);
    private static final Map<String, Set<String>> TYPES_OF_DEAL = Map.of(
            "매매", Set.of("T1", "T2", "T3", "T5"),
            "전세", Set.of("T1", "T2", "T3", "T5"),
            "월세", Set.of("T1", "T2", "T3", "T4"));

    /** 고른 질문. months는 해시에 넣은 달 수(T3은 1·3·6, 나머지는 12)다. */
    public record Question(String type, int months, int index, String text) {
        /** 글 없이: 유형, 달 수, 틀 번호만(질문 글에는 매물 이름이 든다). */
        @Override
        public String toString() {
            return "Question[유형=" + type + ", 달 수=" + months + ", 틀=" + index + "]";
        }
    }

    private final Map<String, List<String>> templates;

    private Questions(Map<String, List<String>> templates) {
        this.templates = templates;
    }

    /**
     * 틀 파일을 읽는다. 지문(줄 끝을 LF로 맞춘 SHA-256, 하네스와 같은 셈)이 다르거나 꼴이 다르면 IOException이다(일꾼이 켜지지 않는다, 4.7).
     * 사용자 PC는 이 파일을 CRLF로 꺼내므로 줄 끝을 맞춘 뒤 대고 읽는다.
     */
    public static Questions load(Path file) throws IOException {
        byte[] bytes = Prints.lf(Files.readAllBytes(file));
        if (!Prints.sha256(bytes).equals(SHA256)) {
            throw new IOException("틀 파일의 지문이 다르다");
        }
        JsonNode t = new ObjectMapper().readTree(bytes).get("templates");
        if (t == null || !t.isObject()) {
            throw new IOException("틀 파일에 templates가 없다");
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        Iterator<String> names = t.fieldNames();
        while (names.hasNext()) {
            String type = names.next();
            if (!TYPES.contains(type)) {
                throw new IOException("틀 파일에 모르는 유형이 있다");
            }
            List<String> list = new ArrayList<>();
            for (JsonNode s : t.get(type)) {
                String text = s.asText();
                if (!s.isTextual() || !Normalizer.isNormalized(text, Normalizer.Form.NFC)
                        || text.replace(NAME_SLOT, "").matches("(?s).*[{}].*")) {
                    throw new IOException("틀 글의 꼴이 다르다");
                }
                if (type.equals("T3") && periodOf(text) == 0) {
                    throw new IOException("T3 틀에 기간 말이 하나가 아니다");
                }
                list.add(text);
            }
            out.put(type, List.copyOf(list));
        }
        if (!out.keySet().equals(Set.copyOf(TYPES))) {
            throw new IOException("틀 파일의 유형이 다섯이 아니다");
        }
        Questions q = new Questions(Collections.unmodifiableMap(out));
        for (String type : TYPES) {
            for (int m : type.equals("T3") ? List.of(1, 3, 6) : List.of(12)) {
                if (q.candidates(type, m).isEmpty()) {
                    throw new IOException("후보 틀이 없는 유형·달 수가 있다");
                }
            }
        }
        return q;
    }

    /**
     * @param months T3이면 1·3·6, 다른 유형이면 null
     * @param name   {@link Names#clean}을 지난 이름
     */
    public Question pick(String complexId, String deal, String type, Integer months, String name) throws BadRequest {
        Set<String> allowed = TYPES_OF_DEAL.get(deal);
        if (allowed == null) {
            throw new IllegalArgumentException("거래 갈래");
        }
        if (type == null || !allowed.contains(type)) {
            throw new BadRequest("거래와 맞지 않는 질문 유형");
        }
        int period;
        if (type.equals("T3")) {
            if (months == null || (months != 1 && months != 3 && months != 6)) {
                throw new BadRequest("T3의 달 수");
            }
            period = months;
        } else {
            if (months != null) {
                throw new BadRequest("T3이 아닌 유형의 달 수");
            }
            period = 12;
        }
        List<Integer> cand = candidates(type, period);
        long h = ByteBuffer.wrap(Prints.digest((complexId + "|" + type + "|" + period).getBytes(StandardCharsets.UTF_8)), 0, 8)
                .getLong();
        int index = cand.get((int) Long.remainderUnsigned(h, cand.size()));
        String text = templates.get(type).get(index).replace(NAME_SLOT, name);
        if (!Normalizer.isNormalized(text, Normalizer.Form.NFC) || text.indexOf('{') >= 0 || text.indexOf('}') >= 0) {
            throw new IllegalStateException("질문 글이 NFC가 아니거나 중괄호가 남았다");
        }
        return new Question(type, period, index, text);
    }

    /** 그 유형·달 수의 후보 틀 자리(유형 목록 안, 파일 차례). */
    List<Integer> candidates(String type, int period) {
        List<Integer> out = new ArrayList<>();
        List<String> list = templates.get(type);
        for (int i = 0; i < list.size(); i++) {
            if (!type.equals("T3") ? period == 12 : periodOf(list.get(i)) == period) {
                out.add(i);
            }
        }
        return out;
    }

    /** 유형의 틀 수(시험과 기록용). */
    public int size(String type) {
        return templates.get(type).size();
    }

    /** T3 틀 글의 기간 말이 정하는 달 수. 기간 말이 하나가 아니면 0. */
    static int periodOf(String text) {
        int found = 0;
        for (Map.Entry<String, Integer> e : T3_PERIODS.entrySet()) {
            if (text.contains(e.getKey())) {
                if (found != 0) {
                    return 0;
                }
                found = e.getValue();
            }
        }
        return found;
    }
}
