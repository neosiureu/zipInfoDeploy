package com.zipinfo.data.version;

import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.ai.data.DataFiles;
import com.zipinfo.ai.data.Hashes;
import com.zipinfo.ai.data.History;
import com.zipinfo.ai.data.TradeStore;
import com.zipinfo.ai.data.ValidityTable;
import com.zipinfo.ai.data.Window;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.data.replay.ReplayBuild;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 엔진이 판을 쓰는 자리(3단계 설계 b판 2.3, 상대 b판 검토).
 * <ul>
 * <li>ai-core의 공개 함수를 그대로 부른다: TradeStore.load, ValidityTable.load, History.load(그 판 version.txt의 창, 5단계 d판 3절).
 *     주소는 넘겨받은 것(7번 전까지는 얼린 juso_road_v1.csv의 AddressBook)이다. DataFiles.load와 같은 길이다.</li>
 * <li>열 때 다섯 파일을 version.txt의 해시와, 이력을 HISTORY_SHA256과 댄다. 다르면 열지 않는다.</li>
 * <li>질문 하나가 시작할 때 {@link #pin()}으로 (판 ID, DataSet)을 받아 끝까지 쓴다. 판이 바뀌어도 돌던 질문은 옛 것을 쓴다.</li>
 * <li>새 판은 바탕 스레드 하나에서 한 번만 연다. 여는 동안에는 옛 판을 준다. 질문 안에서는 열지 않는다.</li>
 * <li>열기가 실패하면(해시 다름 등) 옛 판을 계속 주고 기록한다. 같은 판은 다시 열려 하지 않는다.</li>
 * </ul>
 * 처음 판은 {@link #open}이 그 자리에서 연다(질문을 받기 전). 메모리: 판 하나 약 200MB, 바꾸는 동안 둘이 겹친다.
 */
public final class VersionStore implements AutoCloseable {
    public record Pinned(String id, DataSet data) {}

    private final Root root;
    private final Path history;
    private final AddressSource addresses;
    private final Consumer<String> log;
    private final ExecutorService loader;
    private final Set<String> refused = ConcurrentHashMap.newKeySet();
    private volatile Pinned current;
    private String loading;
    /** 시험용: 바탕 열기가 시작할 때 부른다(기본은 아무것도 하지 않는다). 열기가 질문을 막지 않는지 볼 때 쓴다. */
    volatile Runnable beforeLoad = () -> { };

    private VersionStore(Root root, Path history, AddressSource addresses, Consumer<String> log) {
        this.root = root;
        this.history = history;
        this.addresses = addresses;
        this.log = log;
        this.loader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "version-loader");
            t.setDaemon(true);
            return t;
        });
    }

    /** 지금 판을 연다. 지금 판이 없거나 열 수 없으면 IOException(서버가 뜨기 전에 알게). */
    public static VersionStore open(Path rootDir, Path history, AddressSource addresses, Consumer<String> log)
            throws IOException {
        VersionStore s = new VersionStore(new Root(rootDir), history, addresses, log);
        String id = s.root.read(s.root.current());
        if (id == null) {
            s.close();
            throw new IOException("지금 판(current)이 없다");
        }
        try {
            s.current = new Pinned(id, s.load(id));
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
        }
        log.accept("판 " + id + "을 열었다");
        return s;
    }

    /** 질문 하나가 쓸 판. 막히지 않는다. 지금 판이 바뀌었으면 바탕에서 열기를 시작하고, 끝날 때까지는 옛 판을 준다. */
    public Pinned pin() {
        poll();
        return current;
    }

    private void poll() {
        String id;
        try {
            id = root.read(root.current());
        } catch (IOException | RuntimeException e) {
            log.accept("current를 읽지 못했다(옛 판을 준다): " + e.getMessage());
            return;
        }
        if (id == null || id.equals(current.id()) || refused.contains(id)) {
            return;
        }
        synchronized (this) {
            if (id.equals(loading)) {
                return;
            }
            loading = id;
        }
        loader.execute(() -> {
            try {
                beforeLoad.run();
                DataSet d = load(id);
                current = new Pinned(id, d);
                log.accept("판 " + id + "을 열었다");
            } catch (Throwable e) {
                refused.add(id);
                log.accept("판 " + id + "을 열지 않았다(" + current.id() + "을 계속 준다): " + e.getMessage());
            } finally {
                synchronized (this) {
                    if (id.equals(loading)) {
                        loading = null;
                    }
                }
            }
        });
    }

    DataSet load(String id) throws IOException {
        Path v = root.version(id);
        VersionInfo info = VersionInfo.read(v.resolve(VersionInfo.NAME));
        if (!id.equals(info.id())) {
            throw new IOException(VersionInfo.NAME + "의 판 ID가 폴더 이름과 다르다");
        }
        info.verify(v, ReplayBuild.OUT_FILES);
        Hashes.require(history, DataFiles.HISTORY_SHA256);
        Window w = VersionWindow.of(info);
        return new DataSet(TradeStore.load(v.resolve("replay_trades_v1.csv"), v.resolve("replay_bundles_v1.csv")),
                ValidityTable.load(v.resolve("validity_v1.csv")), History.load(history, w), addresses, w);
    }

    /** 시험용: 바탕 열기가 다 끝날 때까지 기다린다. */
    boolean awaitIdle(long millis) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() < end) {
            synchronized (this) {
                if (loading == null) {
                    return true;
                }
            }
            Thread.sleep(10);
        }
        return false;
    }

    @Override
    public void close() {
        loader.shutdownNow();
    }
}
