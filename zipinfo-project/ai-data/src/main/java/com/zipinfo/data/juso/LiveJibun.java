package com.zipinfo.data.juso;

import com.zipinfo.data.clean.FrozenJibun;
import com.zipinfo.data.clean.JibunLookup;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 지번 검색의 부르기 구현(파이썬 picker juso.Juso의 live 모드, 3단계 설계 b판 4.2). 다듬기가 리 겹침·갈라진 동에서 부른다.
 * <ul>
 * <li>쌓는 파일({@code <자료 뿌리>/juso/juso_jibun.csv})에 있는 검색어는 부르지 않는다.</li>
 * <li>없으면 쪽을 다 받은 뒤 한 번에 덧붙이고 fsync 한다. 판정은 쓴 파일을 {@link FrozenJibun#load}로 다시 읽어서만 한다.</li>
 * <li>키는 부를 일이 생길 때 처음 찾는다. 얼린 원문처럼 부를 일이 없으면 키가 없어도 된다.</li>
 * <li>실패(한도·키·통신·꼴)는 {@link JusoException}이다. 판을 만들지 않는다.</li>
 * </ul>
 * make·import 안에서만 쓴다(자료 뿌리 잠금 안, 한 스레드).
 */
public final class LiveJibun implements JibunLookup {
    private final Path file;
    private final Supplier<JusoClient> client;
    private final JusoPager pager;
    private FrozenJibun table;
    private JusoClient c;
    private int added;

    private LiveJibun(Path file, Supplier<JusoClient> client, JusoPager pager, FrozenJibun table) {
        this.file = file;
        this.client = client;
        this.pager = pager;
        this.table = table;
    }

    public static LiveJibun open(Path file, Supplier<JusoClient> client, JusoPager pager) throws IOException {
        return new LiveJibun(file, client, pager, FrozenJibun.load(file));
    }

    /** make의 길(7-0 설계 d판 5절): 잠금 안에서 깨진 꼬리(마지막 검색어 묶음)를 고친 뒤 연다. */
    public static LiveJibun open(Path file, Supplier<JusoClient> client, JusoPager pager, TailRepair repair) throws IOException {
        repair.fix(file, FrozenJibun.HEADER);
        return open(file, client, pager);
    }

    /** 이번에 새로 부른 검색어 수. */
    public int added() {
        return added;
    }

    /** 이번에 쓴 HTTP 시도 수(다시 부르기 포함). */
    public int calls() {
        return c == null ? 0 : c.calls();
    }

    @Override
    public List<Map<String, String>> lookup(String query) {
        List<Map<String, String>> r = table.find(query);
        if (r != null) {
            return r;
        }
        if (c == null) {
            c = client.get();
        }
        try {
            List<List<String>> rows = pager.fetch(c, query, JusoClient.JIBUN);
            JusoPager.append(file, FrozenJibun.HEADER, rows);
            added++;
            pager.pause();
            table = FrozenJibun.load(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JusoException("도로명주소를 부르는 중에 끊겼다");
        }
        return table.lookup(query);
    }
}
