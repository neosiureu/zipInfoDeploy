package com.zipinfo.data.history;

import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.Molit;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * code.go.kr 법정동 검색 쪽 받기(5단계 d판 4절). 얼린 24쪽을 받은 주소와 같은 조건으로 GET 한다.
 * <ul>
 * <li>주소는 수집 기록과 velog 초안에 적은 code.go.kr 고리와 같은 꼴이다(폐지 포함 전체, 읍면동·리 전체, 한 쪽 300행,
 *     상위지역코드·생성일·폐지일 칸). 시도·시군구만 쪽마다 다르다. 시도 통째 쪽은 시군구가 {@code *}다.</li>
 * <li>실제로 같은 꼴의 쪽이 오는지는 PC에서 {@code history-check}로 처음 본다(d판 4절 열린 것).</li>
 * <li>답이 200이 아니거나 통신이 끊기면 두 번까지 다시 부른다. 답은 엄격한 UTF-8로 읽는다(얼린 쪽이 UTF-8이다).
 *     UTF-8로 읽히지 않으면 {@link Refused}다. 글자 꼴이 바뀐 것이니 다시 부르지 않는다.</li>
 * <li>예외 글에는 주소를 넣지 않는다(주소에 지역 코드가 든다).</li>
 * </ul>
 */
public final class CodegoClient {
    public static final String DEFAULT_BASE = "https://www.code.go.kr";
    static final String PATH = "/stdcode/regCodeL.do";
    static final String UA = "Mozilla/5.0 (compatible; zipinfo-ai-data/1; history-check)";
    public static final List<Integer> RETRY_WAITS = List.of(2, 5);
    private static final Pattern PAGE = Pattern.compile("([0-9]{2})_([0-9]{3}|all)");

    /** 받기는 됐으나 쓸 수 없는 답(상태 코드, 글자 꼴). 글에는 코드·주소가 없다. */
    public static final class Refused extends IOException {
        public Refused(String message) {
            super(message);
        }
    }

    private final Http http;
    private final String base;
    private final List<Integer> retryWaits;
    private final Molit.Sleeper sleeper;

    public CodegoClient(Http http, String base, List<Integer> retryWaits, Molit.Sleeper sleeper) {
        this.http = http;
        this.base = base;
        this.retryWaits = List.copyOf(retryWaits);
        this.sleeper = sleeper;
    }

    /** 얼린 쪽 이름(시도_시군구 꼴 "99_999", 시도 통째는 "99_all")에서 시도·시군구를 읽는다. 꼴이 다르면 null. */
    public static String[] target(String page) {
        Matcher m = PAGE.matcher(page);
        if (!m.matches()) {
            return null;
        }
        return new String[] {m.group(1), m.group(2).equals("all") ? "*" : m.group(2)};
    }

    /** 검색 주소의 물음 부분. 시도·시군구 말고는 얼린 쪽을 받은 고리와 같다. */
    public static String query(String sido, String sgg) {
        return "cPage=1&pageSize=300&sidoCd=" + sido + "&sggCd=" + sgg + "&umdCd=*&riCd=*&disuseAt=ALL&codeseId=00002"
                + "&chkHigh=0&chkCrtDt=0&chkClsDt=0&chkWantCnt=3&searchOk=0";
    }

    /** 쪽 하나의 글. 다시 부르기를 다 해도 안 되면 IOException(마지막 것). */
    public String page(String sido, String sgg) throws IOException, InterruptedException {
        URI uri = URI.create(base + PATH + "?" + query(sido, sgg));
        for (int attempt = 0; ; attempt++) {
            IOException failure;
            try {
                Http.Response r = http.get(uri, UA);
                if (r.status() == 200) {
                    return decode(r.body());
                }
                failure = new Refused("응답 " + r.status());
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                failure = e;
            }
            if (attempt >= retryWaits.size()) {
                throw failure;
            }
            sleeper.sleep(retryWaits.get(attempt) * 1000L);
        }
    }

    static String decode(byte[] body) throws Refused {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException e) {
            throw new Refused("답이 UTF-8로 읽히지 않는다");
        }
    }
}
