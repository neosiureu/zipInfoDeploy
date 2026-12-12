package com.zipinfo.service.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.ai.model.ModelError;
import com.zipinfo.ai.model.ModelSession;
import com.zipinfo.ai.model.ModelTurn;
import com.zipinfo.ai.model.StopKind;
import com.zipinfo.ai.model.ToolCall;
import com.zipinfo.ai.model.UserPart;
import com.zipinfo.ai.tools.ToolSpecs;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** 각본대로 답하는 가짜 모델. 부른 길(send·resend)과 부른 스레드를 적고, 끊긴 모델 스레드 수를 센다. */
final class FakeModel implements ModelClient {
    static final ObjectMapper M = new ObjectMapper();

    interface Step {
        ModelTurn act() throws ModelError, InterruptedException;
    }

    final Deque<Step> steps = new ArrayDeque<>();
    final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    final List<String> threads = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger interrupted = new AtomicInteger();

    FakeModel then(Step s) {
        steps.add(s);
        return this;
    }

    FakeModel then(ModelTurn t) {
        return then(() -> t);
    }

    @Override
    public ModelSession open(String system, List<ToolSpecs.Spec> tools) {
        return new ModelSession() {
            @Override
            public ModelTurn send(List<UserPart> parts) throws ModelError {
                calls.add("send");
                return next();
            }

            @Override
            public ModelTurn resend() throws ModelError {
                calls.add("resend");
                return next();
            }

            @Override
            public ModelTurn replay(List<UserPart> parts, JsonNode raw, long millis) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private ModelTurn next() throws ModelError {
        threads.add(Thread.currentThread().getName());
        Step s;
        synchronized (steps) {
            s = steps.poll();
        }
        if (s == null) {
            throw new IllegalStateException("각본이 끝났다");
        }
        try {
            return s.act();
        } catch (InterruptedException e) {
            interrupted.incrementAndGet();
            throw new IllegalStateException("모델 스레드가 끊겼다");
        }
    }

    /** 토큰: 입력 100, 캐시 읽기 1000, 캐시 쓰기 200(5분), 출력 50. */
    static JsonNode raw() {
        ObjectNode r = M.createObjectNode();
        ObjectNode u = r.putObject("usage");
        u.put("input_tokens", 100).put("cache_read_input_tokens", 1000).put("cache_creation_input_tokens", 200).put("output_tokens", 50);
        u.putObject("cache_creation").put("ephemeral_5m_input_tokens", 200).put("ephemeral_1h_input_tokens", 0);
        return r;
    }

    static ModelTurn tool(String id, String name, JsonNode input) {
        return new ModelTurn(StopKind.TOOL_USE, "tool_use", null, List.of(new ToolCall(id, name, input)), "", 100, 1000, 200, 50, 10, raw());
    }

    static ModelTurn end() {
        return new ModelTurn(StopKind.END_TURN, "end_turn", null, List.of(), "글", 100, 1000, 200, 50, 10, raw());
    }

    static Step error(ModelError.Category c, int status, String type, String code, Long retryAfter) {
        return () -> {
            throw new ModelError(c, status, type, code, "가짜 오류", retryAfter, null);
        };
    }

    /** millis만큼 자고(끊기면 끊긴 수를 센다) end를 준다. */
    static Step slow(long millis) {
        return () -> {
            Thread.sleep(millis);
            return end();
        };
    }
}
