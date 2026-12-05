package com.zipinfo.data.replay;

import com.zipinfo.ai.data.Window;
import com.zipinfo.data.FileOps;
import com.zipinfo.data.Stop;
import com.zipinfo.data.clean.CodegoHistory;
import com.zipinfo.data.clean.JibunLookup;
import com.zipinfo.data.raw.SnapshotZip;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 2단계 build의 본체(원문 zip → 다섯 파일). 2단계 {@code build} 명령과 3단계 판 만들기가 같이 쓴다.
 * 읽는 차례와 멈춤 글은 2단계와 같다. 지번 검색은 2단계가 얼린 파일(FrozenJibun), 3단계가 부르기 구현(LiveJibun)을 넘긴다.
 */
public final class Build {
    private Build() {}

    /** 지번 검색을 여는 때를 2단계와 같게 둔다(이력 다음, 매물 앞). */
    public interface JibunOpener {
        JibunLookup open() throws IOException;
    }

    /**
     * dir(없는 새 폴더)에 다섯 파일을 쓴다. 입력 해시의 juso는 다듬기가 끝난 뒤의 jusoFile이다(부르기로 늘었으면 늘어난 파일).
     * 멈추면 dir을 지우고 원래 예외를 다시 던진다(입력 해시, 셈 파일까지 덮는다. 지우기 실패는 원래 예외에 붙인다).
     * 창 w: 받을 달, 법정동 이력 창, summary의 창 줄. 2단계 build와 import는 DataFiles.WINDOW_V1, make는 판의 창이다(5단계 d판 3절).
     */
    public static ReplayBuild.Counts run(Path snap, Window w, Path codesFile, Path listings, Path historyFile,
                                         JibunOpener jibun, Path jusoFile, Path dir) throws IOException {
        if (Files.exists(dir)) {
            throw new Stop("결과 폴더가 이미 있다(덮어쓰지 않는다): " + dir.getFileName());
        }
        List<String> codes = Inputs.codes(codesFile);
        List<String> months = Inputs.months(w);
        CodegoHistory hist = CodegoHistory.load(historyFile, w);
        JibunLookup juso = jibun.open();
        List<String> areas = Inputs.areas(listings);
        try {
            ReplayBuild.Counts c;
            try (SnapshotZip raw = new SnapshotZip(snap)) {
                c = ReplayBuild.run(raw, hist, codes, months, juso, areas, dir);
            }
            List<String[]> inputs = new ArrayList<>();
            inputs.add(new String[] {"snap", ReplayBuild.sha256(snap)});
            inputs.add(new String[] {"codes", ReplayBuild.sha256(codesFile)});
            inputs.add(new String[] {"listings", ReplayBuild.sha256(listings)});
            inputs.add(new String[] {"history", ReplayBuild.sha256(historyFile)});
            inputs.add(new String[] {"juso", Files.exists(jusoFile) ? ReplayBuild.sha256(jusoFile) : "없음"});
            ReplayBuild.writeSummary(dir.resolve("summary_v1.txt"), ReplayBuild.summary(inputs, w.first(), w.last(), c));
            return c;
        } catch (RuntimeException | IOException e) {
            FileOps.cleanupAfter(dir, e);
            throw e;
        }
    }

    /** 화면에 내는 셈 한 줄(2단계 build와 같다). */
    public static String countLine(ReplayBuild.Counts c) {
        long skip = c.cancelSkip.values().stream().mapToLong(Long::longValue).sum();
        return "묶음 " + c.bundles + ", 쪽 " + c.pages + ", 받은 " + c.items + ", 남긴 " + c.kept + ", 뺀 " + c.dropped
                + ", 못 정함 " + c.unresolved + ", 해제 줄 " + c.cancels + "(열쇠 못 만듦 " + skip + "), 유효성 " + c.validityRows;
    }
}
