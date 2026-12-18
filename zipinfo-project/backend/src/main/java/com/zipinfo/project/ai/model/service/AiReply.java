package com.zipinfo.project.ai.model.service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 백엔드가 프런트에 줄 답: HTTP 상태와 JSON 몸(7-1d 설계 b판 4·5절). {@link #toString()}은 몸의 값을 내지 않는다(답 글이 들 수 있다).
 */
public record AiReply(int status, Map<String, Object> body) {

    public AiReply {
        body = Collections.unmodifiableMap(new LinkedHashMap<>(body));
    }

    static AiReply of(int status, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return new AiReply(status, m);
    }

    static AiReply unauthorized() {
        return of(401, "status", "unauthorized");
    }

    static AiReply bad() {
        return of(400, "status", "bad_request");
    }

    static AiReply notFound() {
        return of(404, "status", "not_found");
    }

    /** 200 refused와 갈래, 화면 말. */
    static AiReply refused(String kind) {
        return of(200, "status", "refused", "kind", kind, "message", AiMessages.of(kind));
    }

    /** 회원 하루 횟수를 다 씀(갈래는 일꾼의 하루 돈과 같은 LIMIT, 말이 다르다). */
    static AiReply memberLimit() {
        return of(200, "status", "refused", "kind", "LIMIT", "message", AiMessages.MEMBER_LIMIT);
    }

    @Override
    public String toString() {
        return "AiReply[" + status + ", " + body.get("status") + (body.containsKey("kind") ? ", " + body.get("kind") : "") + "]";
    }
}
