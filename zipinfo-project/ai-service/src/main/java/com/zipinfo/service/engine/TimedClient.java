package com.zipinfo.service.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.zipinfo.ai.model.ModelClient;
import com.zipinfo.ai.model.ModelError;
import com.zipinfo.ai.model.ModelSession;
import com.zipinfo.ai.model.ModelTurn;
import com.zipinfo.ai.model.UserPart;
import com.zipinfo.ai.tools.ToolSpecs;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 한 실행의 3분 감싸개(7-1 설계 g판 4.5 "3분 상한"). 모델 부르기만 따로 스레드(모델 스레드 묶음)에서 하고, 남은 시간만큼만 기다린다.
 * <ul>
 * <li>루프 스레드(도구를 돌리는 스레드)는 끊지 않는다. 도구가 주소 파일에 덧붙이는 중에 끊기면 파일이 깨질 수 있기 때문이다.</li>
 * <li>남은 시간이 지나면 그 모델 스레드만 끊고(future.cancel) {@link RunTimeout}을 던진다. 끊긴 부름은 늦어도 요청 시간 초과 안에 끝난다.</li>
 * <li>도구가 남은 시간을 넘겨 돌았으면 다음 모델 부름 앞에서 부르지 않고 {@link RunTimeout}이다.</li>
 * <li>요청은 바꾸지 않고 그대로 넘긴다. 받은 응답은 {@code onTurn}으로 넘겨 돈을 센다. 끊긴 부름 수는 {@link #cut()}이다.</li>
 * </ul>
 */
final class TimedClient implements ModelClient {
    private final ModelClient base;
    private final ExecutorService pool;
    private final LongSupplier nanos;
    private final long deadline;
    private final Consumer<ModelTurn> onTurn;
    private volatile int cut;

    /** deadline: nanos()의 값으로 본 끝. */
    TimedClient(ModelClient base, ExecutorService pool, LongSupplier nanos, long deadline, Consumer<ModelTurn> onTurn) {
        this.base = base;
        this.pool = pool;
        this.nanos = nanos;
        this.deadline = deadline;
        this.onTurn = onTurn;
    }

    int cut() {
        return cut;
    }

    long left() {
        return deadline - nanos.getAsLong();
    }

    @Override
    public ModelSession open(String system, List<ToolSpecs.Spec> tools) {
        ModelSession in = base.open(system, tools);
        return new ModelSession() {
            @Override
            public ModelTurn send(List<UserPart> parts) throws ModelError {
                return call(() -> in.send(parts));
            }

            @Override
            public ModelTurn resend() throws ModelError {
                return call(in::resend);
            }

            @Override
            public ModelTurn replay(List<UserPart> parts, JsonNode raw, long millis) {
                throw new UnsupportedOperationException("일꾼의 고리는 replay를 부르지 않는다");
            }
        };
    }

    private ModelTurn call(Callable<ModelTurn> c) throws ModelError {
        long left = left();
        if (left <= 0) {
            throw new RunTimeout();
        }
        Future<ModelTurn> f = pool.submit(c);
        try {
            ModelTurn t = f.get(left, TimeUnit.NANOSECONDS);
            onTurn.accept(t);
            return t;
        } catch (TimeoutException e) {
            f.cancel(true);
            cut++;
            throw new RunTimeout();
        } catch (InterruptedException e) {
            f.cancel(true);
            cut++;
            Thread.currentThread().interrupt();
            throw new RunTimeout();
        } catch (ExecutionException e) {
            Throwable x = e.getCause();
            if (x instanceof ModelError me) {
                throw me;
            }
            if (x instanceof RuntimeException re) {
                throw re;
            }
            if (x instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException(x);
        }
    }

    /** 한 실행의 시간이 다 됐다. RETRY_LATER(TIME)로 끝낸다. */
    static final class RunTimeout extends RuntimeException {
        RunTimeout() {
            super("한 실행의 시간이 다 됐다", null, false, false);
        }
    }
}
