package com.zipinfo.project.ai.model.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * AI 일꾼 부르기(7-1d 설계 b판 7절). JDK {@link HttpClient}(HTTP/1.1, 프록시 없음)로 127.0.0.1의 일꾼에 간다.
 * <ul>
 * <li>결과는 셋이다: {@link Response}(상태와 몸), {@link NotSent}(원인 사슬에 {@link ConnectException}: 요청이 가지 않음),
 *     {@link NoResponse}(그 밖의 IOException과 시간 초과: 일꾼에 일이 생겼을 수 있음).</li>
 * <li>가르는 차례: 원인 사슬의 ConnectException을 먼저 본다. {@code HttpConnectTimeoutException}은 {@code HttpTimeoutException}의
 *     아래 꼴이고 원인이 ConnectException이라, 시간 초과를 먼저 잡으면 연결 시간 초과가 "응답 없음"으로 잘못 간다.</li>
 * <li>ObjectMapper는 여기 안에 둔다. 스프링 빈으로 내놓으면 부트의 매퍼가 빠져 사이트 전체 JSON이 바뀐다.</li>
 * <li>일꾼 주소가 꼴이 틀리면 켤 때 멈추지 않고, 부를 때마다 {@link NotSent}다(사이트의 다른 기능은 돌아야 한다).</li>
 * <li>요청을 짓거나 보내기 전에 나는 런타임 예외({@link IllegalArgumentException}, {@link SecurityException})도 {@link NotSent}다.
 *     JDK {@code HttpClient.send}는 이 둘만 런타임 예외로 내고 나머지는 IOException으로 싼다. 그 밖의 런타임 예외는 {@link NoResponse}로 둔다
 *     (일이 생겼는지 모르면 칸을 그대로 두는 쪽).</li>
 * </ul>
 */
public final class WorkerClient {
    public static final Duration CONNECT = Duration.ofSeconds(5);
    public static final Duration TIMEOUT = Duration.ofSeconds(5);
    public static final String TOKEN_HEADER = "X-Worker-Token";
    static final Pattern JOB_ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /** 부른 결과. */
    public sealed interface Result permits Response, NotSent, NoResponse {
    }

    /** 일꾼이 답했다. 몸이 JSON이 아니면 {@code body}는 null이다. */
    public record Response(int status, JsonNode body) implements Result {
        @Override
        public String toString() {
            return "Response[" + status + "]";
        }
    }

    /** 요청이 가지 않았다(연결 거절, 연결 시간 초과, 주소 꼴 틀림). */
    public record NotSent(String error) implements Result {
    }

    /** 보냈는데 답을 받지 못했다(시간 초과, 보낸 뒤 끊김 등). */
    public record NoResponse(String error) implements Result {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http;
    private final URI base;
    private final String token;
    private final Duration timeout;

    public WorkerClient(String baseUrl, String token, Duration connect, Duration timeout) {
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).proxy(HttpClient.Builder.NO_PROXY).connectTimeout(connect)
                .build();
        this.base = parse(baseUrl);
        this.token = token == null ? "" : token;
        this.timeout = timeout;
    }

    /** 주소 꼴이 맞는가(http·https와 호스트가 있음). */
    public boolean usable() {
        return base != null;
    }

    /** 주소 글의 꼴이 맞는가(켤 때 알림용). */
    public static boolean urlUsable(String url) {
        return parse(url) != null;
    }

    /** 토큰을 머리 값으로 쓸 수 있는가: 비지 않았고, JDK가 머리 값으로 받는 글(줄바꿈·제어 글자·255 넘는 글자 없음)이다. */
    public static boolean tokenUsable(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            HttpRequest.newBuilder(URI.create("http://127.0.0.1/")).header(TOKEN_HEADER, token);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** {@code POST /v1/jobs}. */
    public Result post(Map<String, Object> body) {
        if (base == null) {
            return new NotSent("주소 꼴");
        }
        HttpRequest r;
        try {
            byte[] b = json.writeValueAsBytes(body);
            r = HttpRequest.newBuilder(base.resolve("/v1/jobs")).timeout(timeout).header(TOKEN_HEADER, token)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(b)).build();
        } catch (IOException | RuntimeException e) {
            return new NotSent(e.getClass().getName());
        }
        return send(r);
    }

    /** {@code GET /v1/jobs/{job}}. 일 ID는 부르는 쪽이 꼴을 본 뒤에 넘긴다. */
    public Result get(String job) {
        if (base == null) {
            return new NotSent("주소 꼴");
        }
        if (!JOB_ID.matcher(job).matches()) {
            throw new IllegalArgumentException("일 ID 꼴");
        }
        HttpRequest r;
        try {
            r = HttpRequest.newBuilder(base.resolve("/v1/jobs/" + job)).timeout(timeout).header(TOKEN_HEADER, token).GET().build();
        } catch (RuntimeException e) {
            return new NotSent(e.getClass().getName());
        }
        return send(r);
    }

    private Result send(HttpRequest r) {
        try {
            HttpResponse<byte[]> res = http.send(r, HttpResponse.BodyHandlers.ofByteArray());
            return new Response(res.statusCode(), readJson(res.body()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new NoResponse(e.getClass().getName());
        } catch (IOException e) {
            return classify(e);
        } catch (IllegalArgumentException | SecurityException e) {
            return new NotSent(e.getClass().getName());
        } catch (RuntimeException e) {
            return new NoResponse(e.getClass().getName());
        }
    }

    /** 예외를 가른다. 원인 사슬에 ConnectException이 있으면 {@link NotSent}, 없으면 {@link NoResponse}다. 사슬은 32고리까지 본다(고리가 돌아도 멈춘다). */
    static Result classify(Throwable e) {
        int seen = 0;
        for (Throwable x = e; x != null && seen < 32; x = x.getCause(), seen++) {
            if (x instanceof ConnectException) {
                return new NotSent(e.getClass().getName());
            }
        }
        return new NoResponse(e.getClass().getName());
    }

    private JsonNode readJson(byte[] b) {
        if (b == null || b.length == 0) {
            return null;
        }
        try {
            JsonNode n = json.readTree(b);
            return n == null || n.isMissingNode() ? null : n;
        } catch (IOException e) {
            return null;
        }
    }

    private static URI parse(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI u = new URI(url.trim());
            if (u.getHost() == null || !("http".equals(u.getScheme()) || "https".equals(u.getScheme()))) {
                return null;
            }
            return u;
        } catch (Exception e) {
            return null;
        }
    }
}
