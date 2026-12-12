package com.zipinfo.service.engine;

import com.zipinfo.data.Alerts;
import com.zipinfo.data.version.VersionStore;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 일꾼이 쓰는 판(7-1 설계 g판 4.7). ai-data {@link VersionStore}를 감싸 두 가지를 더한다.
 * <ul>
 * <li><b>판 없음:</b> 지금 판이 없거나 열지 못하면(첫 make 전 등) 켜지기는 한다. {@link #pin()}이 비고(일은 NO_VERSION), 10분마다 다시 연다.</li>
 * <li><b>K05:</b> 판의 잠정 길이가 카드 K05가 말하는 길이와 다르면 그 판을 쓰지 않는다.
 *     켜질 때의 처음 판이면 {@link #startupProblem()}이 글을 내고 일꾼은 켜지지 않는다.
 *     실행 중에 바뀐 판이면 옛 판을 계속 쓰고, 그 판마다 한 번 알림 줄(K05)을 쓴다.</li>
 * </ul>
 * 글에는 판 ID와 달 수만 넣는다(지역 코드·주소는 넣지 않는다).
 */
public final class Versions implements AutoCloseable {
    public static final Duration REOPEN = Duration.ofMinutes(10);

    /** 판 가게(운영은 VersionStore). 시험은 가짜로 바꾼다. */
    public interface Store {
        VersionStore.Pinned pin();

        void close();
    }

    /** 판 가게 열기. 지금 판이 없거나 열지 못하면 IOException. */
    public interface Opener {
        Store open() throws IOException;
    }

    /** 운영의 열기: VersionStore.open(자료 뿌리, 이력 파일, 주소 원천, 로그). */
    public static Opener of(Path rootDir, Path history, com.zipinfo.ai.data.AddressSource addresses, Consumer<String> log) {
        return () -> {
            VersionStore s = VersionStore.open(rootDir, history, addresses, log);
            return new Store() {
                @Override
                public VersionStore.Pinned pin() {
                    return s.pin();
                }

                @Override
                public void close() {
                    s.close();
                }
            };
        };
    }

    private final Opener opener;
    private final int k05;
    private final Clock clock;
    private final Path alertsRoot;
    private final Consumer<String> log;
    private final Set<String> refused = new HashSet<>();
    private Store store;
    private Instant lastTry;
    private VersionStore.Pinned good;
    private String startupProblem;

    public Versions(Opener opener, int k05, Clock clock, Path alertsRoot, Consumer<String> log) {
        this.opener = opener;
        this.k05 = k05;
        this.clock = clock;
        this.alertsRoot = alertsRoot;
        this.log = log;
        if (tryOpen()) {
            VersionStore.Pinned p = store.pin();
            int prov = p.data().window().provMonths();
            if (prov == k05) {
                good = p;
            } else {
                refused.add(p.id());
                startupProblem = "판 " + p.id() + "의 잠정 길이(" + prov + "달)가 카드 K05(" + k05 + "달)와 다르다";
            }
        }
    }

    /** 켜질 때의 처음 판이 K05와 다르면 그 글. 판이 없거나 맞으면 null. */
    public synchronized String startupProblem() {
        return startupProblem;
    }

    /**
     * 이 실행이 쓸 판. 비면 판 없음(NO_VERSION). 판 가게가 열려 있으면 막히지 않는다(새 판은 VersionStore가 바탕에서 연다).
     * 판 가게가 아직 없으면(켤 때 판이 없었음) 10분마다 이 자리에서 연다. 그동안 부른 쪽이 기다린다(판 하나를 다 읽는 시간).
     * 받기는 4.5초 지킴(Jobs.ACCEPT_LIMIT)으로 늦은 요청에 일을 만들지 않는다.
     */
    public synchronized Optional<VersionStore.Pinned> pin() {
        if (store == null) {
            if (lastTry != null && Duration.between(lastTry, clock.instant()).compareTo(REOPEN) < 0) {
                return Optional.empty();
            }
            if (!tryOpen()) {
                return Optional.empty();
            }
        }
        VersionStore.Pinned p = store.pin();
        if (good != null && p.id().equals(good.id())) {
            return Optional.of(good);
        }
        int prov = p.data().window().provMonths();
        if (prov == k05) {
            good = p;
            return Optional.of(p);
        }
        if (refused.add(p.id())) {
            String text = "판 " + p.id() + "의 잠정 길이(" + prov + "달)가 카드 K05(" + k05 + "달)와 달라 "
                    + (good == null ? "쓰지 않는다" : "옛 판 " + good.id() + "을 계속 쓴다");
            log.accept(text);
            try {
                Alerts.append(alertsRoot, clock, "service", "K05", text);
            } catch (IOException e) {
                log.accept("알림 줄을 쓰지 못했다");
            }
        }
        return Optional.ofNullable(good);
    }

    private boolean tryOpen() {
        lastTry = clock.instant();
        try {
            store = opener.open();
            return true;
        } catch (IOException | RuntimeException e) {
            log.accept("판을 열지 않았다(판 없음으로 돌려보내고 " + REOPEN.toMinutes() + "분 뒤 다시 연다): " + e.getMessage());
            return false;
        }
    }

    @Override
    public synchronized void close() {
        if (store != null) {
            store.close();
        }
    }
}
