package com.zipinfo.data.juso;

import com.zipinfo.data.FileOps;
import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.AddressSource;
import com.zipinfo.data.clean.PyCsv;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 매물 주소 검색(도구 search_address)의 부르기 구현(파이썬 prep juso_road.RoadJuso의 live 모드, 3단계 설계 b판 4.3).
 * <ul>
 * <li>{@link AddressBook#clean}으로 다듬은 글로 찾는다. 쌓는 파일({@code <자료 뿌리>/juso/juso_road.csv})은 얼린
 *     juso_road_v1.csv와 같은 꼴이라, 같은 검색어면 재생과 같은 결과를 낸다. 처음 값은 얼린 파일의 사본이다.</li>
 * <li>모르는 검색어면 부르고, 쪽을 다 받은 뒤 덧붙인 다음 파일을 {@link AddressBook#load}로 다시 읽어 그 결과를 낸다.</li>
 * <li>잠금 둘: 검색어마다 잠금(같은 검색어는 한 번만 부른다), 전역 잠금 하나(덧붙이기와 다시 읽기).</li>
 * <li>다듬은 글이 비면 부르지 않고 null이다(재생과 같다).</li>
 * <li>부르기 실패는 {@link LiveAddressException}이다. 모델에 무엇을 줄지는 7번에서 정한다.</li>
 * </ul>
 * 3단계에서는 만들고 가짜 서버로 시험만 한다. 서버에 잇는 것은 7번이다.
 */
public final class LiveAddress implements AddressSource {
    private final Path file;
    private final JusoClient client;
    private final JusoPager pager;
    private final ConcurrentHashMap<String, Object> perQuery = new ConcurrentHashMap<>();
    private final Object global = new Object();
    private volatile AddressBook book;

    private LiveAddress(Path file, JusoClient client, JusoPager pager, AddressBook book) {
        this.file = file;
        this.client = client;
        this.pager = pager;
        this.book = book;
    }

    /** 쌓는 파일이 없으면 seed(얼린 juso_road_v1.csv)를 베껴 만든다. seed도 없으면 머리줄만 쓴다. */
    public static LiveAddress open(Path file, Path seed, JusoClient client, JusoPager pager) throws IOException {
        if (!Files.exists(file)) {
            Path parent = file.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Path tmp = parent.resolve(file.getFileName() + ".tmp");
            if (seed != null && Files.exists(seed)) {
                Files.copy(seed, tmp, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.writeString(tmp, PyCsv.line(AddressBook.HEADER), StandardCharsets.UTF_8);
            }
            FileOps.retry(() -> Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE));
        }
        return new LiveAddress(file, client, pager, AddressBook.load(file));
    }

    public int calls() {
        return client.calls();
    }

    public int size() {
        return book.size();
    }

    @Override
    public List<Map<String, String>> lookup(String query) {
        List<Map<String, String>> r = book.lookup(query);
        if (r != null) {
            return r;
        }
        String q = AddressBook.clean(query);
        if (q.isEmpty()) {
            return null;
        }
        Object lock = perQuery.computeIfAbsent(q, k -> new Object());
        synchronized (lock) {
            r = book.lookup(query);
            if (r != null) {
                return r;
            }
            List<List<String>> rows;
            try {
                rows = pager.fetch(client, q, JusoClient.ROAD);
            } catch (JusoException e) {
                throw new LiveAddressException(e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LiveAddressException("도로명주소를 부르는 중에 끊겼다", e);
            }
            synchronized (global) {
                try {
                    JusoPager.append(file, AddressBook.HEADER, rows);
                    book = AddressBook.load(file);
                } catch (IOException e) {
                    throw new LiveAddressException("주소 파일을 쓰거나 읽지 못했다: " + e.getClass().getSimpleName(), e);
                }
            }
            r = book.lookup(query);
            if (r == null) {
                throw new LiveAddressException("덧붙인 뒤 다시 읽었는데 검색어가 없다");
            }
            perQuery.remove(q, lock);
            return r;
        }
    }
}
