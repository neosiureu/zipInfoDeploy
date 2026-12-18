package com.zipinfo.project.ai.model.service;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.zipinfo.project.ai.model.dto.AiStockRow;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 사이트 백엔드의 AI 비교(7-1d 설계 b판 4·5절). 스프링에 기대지 않는다(껍데기 {@code AiController}·{@code AiConfig}가 부른다).
 * <ul>
 * <li><b>받기(POST):</b> 로그인(회원 번호가 1 이상) → 꺼짐·토큰 → 몸 꼴 → 매물 읽기(없음 404, 판 매물 SOLD, 예외 RETRY_LATER) → 회원 하루 칸 잡기(상한 LIMIT)
 *     → 일꾼 부르기 → 응답으로 가르기(칸을 그대로 둘지 돌려놓을지). 로그인이 없으면 몸도 읽지 않는다.</li>
 * <li><b>묻기(GET):</b> 로그인 → 꺼짐·토큰 → 일 ID 꼴 → 일꾼. 답 글과 기준(창 끝 달, 자료 받은 날)만 옮기고 돈·턴·판 ID는 옮기지 않는다. 세지 않는다.</li>
 * <li>칸을 그대로 두는 것: 202 {@code new: true}, 응답 없음, 아는 꼴이 아닌 2xx. 그 밖은 모두 돌려놓는다. 상한을 넘지 않는 쪽으로 가른다.</li>
 * <li>로그에는 회원 번호, 매물 번호, 상태, 갈래, 예외 클래스 이름만 남긴다. 매물 글·답 글은 남기지 않는다. 일꾼이 준 갈래·까닭도
 *     대문자·숫자·밑줄 꼴일 때만 적는다.</li>
 * <li>설정 꼴의 알림은 켤 때 {@link AiSettings}가 남긴다. 여기서는 토큰을 쓸 수 없으면 말없이 DISABLED다.</li>
 * </ul>
 */
public final class AiService {
    /** 매물 읽기(매퍼). 없으면 null. */
    @FunctionalInterface
    public interface StockReader {
        AiStockRow read(int stockNo);
    }

    static final Pattern TYPE = Pattern.compile("T[1-5]");
    static final Set<String> KEYS = Set.of("stockNo", "type", "months");
    static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,40}");

    /** 몸 읽기는 엄격하다: 같은 칸 두 번, JSON 뒤의 글도 400이다. */
    private final ObjectMapper strict = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final boolean enabled;
    private final boolean hasToken;
    private final StockReader stocks;
    private final WorkerClient worker;
    private final DayCounts counts;
    private final Consumer<String> log;

    public AiService(boolean enabled, String token, StockReader stocks, WorkerClient worker, DayCounts counts, Consumer<String> log) {
        this.enabled = enabled;
        this.hasToken = WorkerClient.tokenUsable(token);
        this.stocks = stocks;
        this.worker = worker;
        this.counts = counts;
        this.log = log;
    }

    record Ask(int stockNo, String type, Integer months) {
    }

    /** {@code POST /api/ai/price-compare}. memberNo가 null이거나 1보다 작으면 로그인이 없는 것으로 본다. */
    public AiReply submit(Integer memberNo, String body) {
        if (memberNo == null || memberNo < 1) {
            return AiReply.unauthorized();
        }
        AiReply off = off();
        if (off != null) {
            return off;
        }
        Ask ask = parse(body);
        if (ask == null) {
            return AiReply.bad();
        }
        AiStockRow row;
        try {
            row = stocks.read(ask.stockNo());
        } catch (RuntimeException e) {
            log.accept("AI 비교: 매물 읽기 예외 " + e.getClass().getName() + " (회원 " + memberNo + ", 매물 " + ask.stockNo() + ")");
            return AiReply.refused("RETRY_LATER");
        }
        if (row == null) {
            return AiReply.notFound();
        }
        if (row.sold()) {
            return AiReply.refused("SOLD");
        }
        Optional<DayCounts.Slot> slot = counts.reserve(memberNo);
        if (slot.isEmpty()) {
            log.accept("AI 비교: 회원 하루 상한 (회원 " + memberNo + ")");
            return AiReply.memberLimit();
        }
        Map<String, Object> send = new LinkedHashMap<>();
        send.put("listing", row.nine());
        send.put("type", ask.type());
        send.put("months", ask.months());
        WorkerClient.Result res = worker.post(send);
        Outcome o = decide(res);
        if (!o.keep()) {
            counts.release(slot.get());
        }
        log.accept("AI 비교 받기: 회원 " + memberNo + ", 매물 " + ask.stockNo() + " → " + o.note() + (o.keep() ? " (센다)" : " (돌려놓음)"));
        return o.reply();
    }

    /** {@code GET /api/ai/price-compare/{job}}. */
    public AiReply poll(Integer memberNo, String job) {
        if (memberNo == null || memberNo < 1) {
            return AiReply.unauthorized();
        }
        AiReply off = off();
        if (off != null) {
            return off;
        }
        if (job == null || !WorkerClient.JOB_ID.matcher(job).matches()) {
            return AiReply.bad();
        }
        WorkerClient.Result res = worker.get(job);
        if (!(res instanceof WorkerClient.Response r) || r.status() != 200 || r.body() == null || !r.body().isObject()) {
            if (!(res instanceof WorkerClient.Response r2 && r2.status() == 404)) {
                log.accept("AI 비교 묻기: 일꾼 " + note(res));
            }
            return AiReply.refused("RETRY_LATER");
        }
        JsonNode b = r.body();
        String status = text(b, "status");
        if ("queued".equals(status) || "running".equals(status)) {
            return AiReply.of(200, "status", status);
        }
        if ("done".equals(status)) {
            JsonNode v = b.path("version");
            Map<String, Object> basis = new LinkedHashMap<>();
            basis.put("windowEnd", text(v, "windowEnd"));
            basis.put("madeOn", text(v, "madeOn"));
            return AiReply.of(200, "status", "done", "answer", text(b, "answer"), "basis", basis);
        }
        if ("failed".equals(status) || "refused".equals(status)) {
            String kind = text(b, "kind");
            return AiReply.of(200, "status", status, "kind", kind, "message", AiMessages.of(kind));
        }
        log.accept("AI 비교 묻기: 모르는 상태");
        return AiReply.refused("RETRY_LATER");
    }

    /** 꺼짐이거나 토큰을 쓸 수 없으면 DISABLED(기다려도 풀리지 않는다). 알림은 켤 때 {@link AiSettings}가 남겼다. */
    private AiReply off() {
        if (!enabled || !hasToken) {
            return AiReply.refused("DISABLED");
        }
        return null;
    }

    /** 몸 꼴: JSON 객체, 칸은 stockNo·type·months뿐, stockNo 양의 정수, type T1~T5, months는 없거나 null이거나 정수. */
    Ask parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        JsonNode n;
        try {
            n = strict.readTree(body);
        } catch (Exception e) {
            return null;
        }
        if (n == null || !n.isObject()) {
            return null;
        }
        for (Iterator<String> it = n.fieldNames(); it.hasNext();) {
            if (!KEYS.contains(it.next())) {
                return null;
            }
        }
        JsonNode no = n.get("stockNo");
        JsonNode type = n.get("type");
        JsonNode months = n.get("months");
        if (no == null || !no.isIntegralNumber() || !no.canConvertToInt() || no.intValue() <= 0) {
            return null;
        }
        if (type == null || !type.isTextual() || !TYPE.matcher(type.textValue()).matches()) {
            return null;
        }
        Integer m = null;
        if (months != null && !months.isNull()) {
            if (!months.isIntegralNumber() || !months.canConvertToInt()) {
                return null;
            }
            m = months.intValue();
        }
        return new Ask(no.intValue(), type.textValue(), m);
    }

    /** 응답으로 가른 결과: 칸을 그대로 둘지, 프런트에 줄 답, 로그 말. */
    record Outcome(boolean keep, AiReply reply, String note) {
    }

    /** 7-1d 설계 b판 4절 표. 2xx는 아는 꼴 셋만 갈래대로 하고 나머지 2xx는 그대로 둔다. */
    static Outcome decide(WorkerClient.Result res) {
        if (res instanceof WorkerClient.NotSent n) {
            return new Outcome(false, AiReply.refused("RETRY_LATER"), "가지 않음 " + n.error());
        }
        if (res instanceof WorkerClient.NoResponse n) {
            return new Outcome(true, AiReply.refused("RETRY_LATER"), "응답 없음 " + n.error());
        }
        WorkerClient.Response r = (WorkerClient.Response) res;
        int s = r.status();
        JsonNode b = r.body();
        if (s >= 200 && s < 300) {
            if (b != null && b.isObject()) {
                String job = text(b, "job");
                String status = text(b, "status");
                JsonNode fresh = b.get("new");
                if (s == 202 && job != null && WorkerClient.JOB_ID.matcher(job).matches() && fresh != null && fresh.isBoolean()) {
                    return new Outcome(fresh.booleanValue(), AiReply.of(200, "job", job, "status", status == null ? "queued" : status),
                            "202 new " + fresh.booleanValue());
                }
                if (s == 200 && "done".equals(status) && job != null && WorkerClient.JOB_ID.matcher(job).matches()) {
                    return new Outcome(false, AiReply.of(200, "job", job, "status", "done"), "200 done(다시 쓰기)");
                }
                if (s == 200 && "refused".equals(status) && text(b, "kind") != null) {
                    String kind = text(b, "kind");
                    String cause = text(b, "cause");
                    return new Outcome(false, AiReply.refused(kind), "200 refused " + code(kind) + (cause == null ? "" : "(" + code(cause) + ")"));
                }
            }
            return new Outcome(true, AiReply.refused("RETRY_LATER"), s + " 모르는 꼴");
        }
        if (s == 400) {
            return new Outcome(false, AiReply.bad(), "400");
        }
        if (s == 503) {
            return new Outcome(false, AiReply.refused("BUSY"), "503");
        }
        return new Outcome(false, AiReply.refused("RETRY_LATER"), "상태 " + s);
    }

    private static String note(WorkerClient.Result res) {
        if (res instanceof WorkerClient.Response r) {
            return "상태 " + r.status();
        }
        if (res instanceof WorkerClient.NotSent n) {
            return "가지 않음 " + n.error();
        }
        return "응답 없음 " + ((WorkerClient.NoResponse) res).error();
    }

    /** 로그에 적는 갈래·까닭: 대문자·숫자·밑줄 꼴만 그대로, 아니면 "?"다. */
    static String code(String s) {
        return s != null && CODE.matcher(s).matches() ? s : "?";
    }

    private static String text(JsonNode n, String key) {
        JsonNode v = n == null ? null : n.get(key);
        return v != null && v.isTextual() ? v.textValue() : null;
    }
}
