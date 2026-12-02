package com.zipinfo.data.fetch;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * GET 하나(3단계 설계 b판 3.2). 제한 시간을 셋 건다.
 * <ul>
 * <li>연결 제한(connectTimeout)</li>
 * <li>요청 제한(HttpRequest.timeout): 자바 21에서는 응답 머리까지만 지킨다.</li>
 * <li>본문까지 덮는 바깥 제한: sendAsync(...).get(제한)이 넘으면 future.cancel(true)로 끊는다.
 *     머리를 보낸 뒤 본문을 멈추는 서버에서 요청 제한만으로는 끝없이 기다린다(여기와 상대가 재현).</li>
 * </ul>
 * 넘거나 끊기거나 gzip이 깨지면 IOException이다. 부르는 쪽은 통신 오류로 보고 다시 부른다.
 */
public final class Http implements Transport {
    public record Response(int status, byte[] body, int wireBytes) {}

    private static final Pattern KEY_PARAM = Pattern.compile("(?i)(serviceKey|confmKey)=[^&\\s\"']+");

    private final HttpClient client;
    private final Duration timeout;

    public Http(Duration connect, Duration timeout) {
        this.client = HttpClient.newBuilder().connectTimeout(connect).followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1).build();
        this.timeout = timeout;
    }

    public Duration timeout() {
        return timeout;
    }

    @Override
    public Response get(URI uri, String userAgent) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept-Encoding", "gzip")
                .header("User-Agent", userAgent).GET().build();
        CompletableFuture<HttpResponse<byte[]>> f = client.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray());
        HttpResponse<byte[]> r;
        try {
            r = f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new HttpTimeoutException("본문까지의 제한 시간을 넘었다(" + timeout.toSeconds() + "초)");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException io) {
                throw io;
            }
            throw new IOException(c == null ? "통신 오류" : c.getClass().getSimpleName(), c);
        } catch (InterruptedException e) {
            f.cancel(true);
            throw e;
        }
        byte[] wire = r.body() == null ? new byte[0] : r.body();
        String enc = r.headers().firstValue("Content-Encoding").orElse("").toLowerCase(Locale.ROOT);
        byte[] body = enc.equals("gzip") ? gunzip(wire) : wire;
        return new Response(r.statusCode(), body, wire.length);
    }

    /** 잘리거나 깨진 gzip은 IOException(ZipException·EOFException)이다. 파이썬 수집기의 EOFError·zlib.error와 같다. */
    static byte[] gunzip(byte[] wire) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(wire))) {
            return in.readAllBytes();
        }
    }

    /** 글 안의 키를 가린다(수집기의 mask). 예외 글에 URI가 들어도 가린다. */
    public static String mask(String text) {
        return text == null ? "" : KEY_PARAM.matcher(text).replaceAll("$1=***");
    }
}
