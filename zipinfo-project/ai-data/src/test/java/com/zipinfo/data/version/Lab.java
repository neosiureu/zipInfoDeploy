package com.zipinfo.data.version;

import com.zipinfo.data.fetch.FakeMolit;
import com.zipinfo.data.fetch.Http;
import com.zipinfo.data.fetch.Molit;
import com.zipinfo.data.fetch.TestClock;
import com.zipinfo.data.history.CodegoClient;
import com.zipinfo.data.history.FakeCodego;
import com.zipinfo.data.juso.FakeJuso;
import com.zipinfo.data.juso.JusoClient;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 판 시험의 실험대: 가짜 국토부(시험 자료 원문을 내주고, 없는 묶음은 0건)와 가짜 도로명주소(기본 0건), 손으로 돌리는 시계.
 * 다시 부르기 기다림과 호출 사이 쉼은 0이다.
 * 법정동 이력 확인(5단계 d판 4절)은 기본으로 미리 해 둔 것으로 둔다: 자료 뿌리에 이 실험대 이력 표의 해시와 확인한 날
 * 2099-12-31을 적은 checked.txt를 둔다(make의 때 판단은 그대로 돌고, 확인할 때가 아니라고 본다). 그래도 부르면 시험이 깨진다.
 * 확인을 보는 시험은 {@link #codego(FakeCodego.Behavior)}로 가짜 code.go.kr을 띄운다(그러면 미리 해 둔 확인을 두지 않는다).
 */
final class Lab implements AutoCloseable {
    static final Path FIXTURE = Path.of("src/test/resources/fixture");
    static final Path REAL_HISTORY = Path.of("../../experiment/frozen/codego/codego_history_v1.csv");
    static final Path FROZEN_CODEGO = Path.of("../../experiment/frozen/codego");

    final Path tmp;
    final Path fixture;
    final Path history;
    final FakeMolit molit;
    final FakeJuso juso;
    final TestClock clock;
    final ByteArrayOutputStream screen = new ByteArrayOutputStream();
    final Root root;
    final Map<String, TreeMap<Integer, byte[]>> pages;
    String molitKey = FakeMolit.KEY;
    String jusoKey = FakeJuso.KEY;
    long minFree = 0;
    Duration maxTime = Duration.ofHours(3);
    boolean historyChecked = true;
    HistoryCheck.Source codego = (sido, sgg) -> {
        throw new AssertionError("이력 확인을 부르지 않아야 한다");
    };
    final List<FakeCodego> codegos = new ArrayList<>();

    Lab(Path tmp, Path fixture, Path history) throws IOException {
        this(tmp, fixture, history, TestClock.kst3am());
    }

    /** 시계를 정해 둔 실험대(받은 시각이 다른 판이 필요할 때). */
    Lab(Path tmp, Path fixture, Path history, TestClock clock) throws IOException {
        this.clock = clock;
        this.tmp = tmp;
        this.fixture = fixture;
        this.history = history;
        this.pages = FakeMolit.pagesOf(fixture.resolve("raw.snapshot"));
        this.molit = new FakeMolit(FakeMolit.serving(pages));
        this.juso = new FakeJuso(q -> FakeJuso.Reply.json(FakeJuso.ok("0", List.of())));
        this.root = new Root(tmp.resolve("root"));
    }

    static Lab b(Path tmp) throws IOException {
        Path b = FIXTURE.resolve("b");
        return new Lab(tmp, b, b.resolve("history.csv"));
    }

    static Lab b(Path tmp, TestClock clock) throws IOException {
        Path b = FIXTURE.resolve("b");
        return new Lab(tmp, b, b.resolve("history.csv"), clock);
    }

    VersionMaker.Settings settings() {
        VersionMaker.Settings s = new VersionMaker.Settings();
        s.root = root;
        s.codes = fixture.resolve("codes.txt");
        s.listings = fixture.resolve("listings.csv");
        s.history = history;
        s.jibunSeed = fixture.resolve("juso.csv");
        s.roadSeed = null;
        s.clock = clock;
        s.sleeper = ms -> { };
        s.out = new PrintStream(screen, true, StandardCharsets.UTF_8);
        s.minFreeBytes = minFree;
        s.sleepMillis = 0;
        s.jusoSleepMillis = 0;
        s.maxTime = maxTime;
        String key = molitKey;
        s.molit = () -> new Molit(new Http(Duration.ofSeconds(2), Duration.ofSeconds(5)), molit.base(), key,
                List.of(0, 0, 0, 0, 0, 0), ms -> { });
        String jk = jusoKey;
        s.juso = hook -> new JusoClient(new Http(Duration.ofSeconds(2), Duration.ofSeconds(5)), juso.url(), jk, List.of(0, 0),
                ms -> { }, hook);
        HistoryCheck.Source src = codego;
        s.codego = () -> src;
        s.codegoPages = FROZEN_CODEGO;
        s.codegoSleepMillis = 0;
        if (historyChecked) {
            preChecked();
        }
        return s;
    }

    /** 미리 해 둔 확인(이 실험대 이력 표의 해시, 확인한 날 2099-12-31). 이미 있으면 두지 않는다. */
    private void preChecked() {
        try {
            Path f = root.history().resolve(HistoryCheck.CHECKED);
            if (!Files.exists(f)) {
                Files.createDirectories(f.getParent());
                Files.writeString(f, "확인한 날\t2099-12-31\n표 해시\t" + HistoryCheck.sha256(Files.readAllBytes(history)) + "\n",
                        StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** 가짜 code.go.kr을 띄우고 이 실험대의 확인이 그것을 부르게 한다(다시 부르기 기다림 0). 미리 해 둔 확인은 두지 않는다. */
    FakeCodego codego(FakeCodego.Behavior b) throws IOException {
        FakeCodego f = new FakeCodego(b);
        codegos.add(f);
        codego = new CodegoClient(new Http(Duration.ofSeconds(2), Duration.ofSeconds(5)), f.base(), List.of(0, 0), ms -> { })::page;
        historyChecked = false;
        return f;
    }

    int make() throws Exception {
        return new VersionMaker(settings()).make();
    }

    /** Main의 make 길(7-0 설계 d판 3절): 끝을 make_last.txt에 적는다. */
    int makeRecorded() throws Exception {
        return new VersionMaker(settings()).makeRecorded();
    }

    /** make_last.txt의 둘째 줄(칸 여섯). 파일이 없으면 null. */
    String[] makeLast() throws IOException {
        Path f = MakeLast.file(root);
        if (!Files.exists(f)) {
            return null;
        }
        List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
        if (lines.size() != 2 || !lines.get(0).equals(MakeLast.HEADER)) {
            throw new AssertionError("make_last.txt 꼴: " + lines);
        }
        return lines.get(1).split("\t", -1);
    }

    int importZip(Path zip) throws Exception {
        return new VersionMaker(settings()).importZip(zip);
    }

    /** 화면 글(줄끝 LF로 맞춤)을 꺼내고 비운다. */
    String screen() {
        String s = screen.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        screen.reset();
        return s;
    }

    String current() throws IOException {
        return root.read(root.current());
    }

    String previous() throws IOException {
        return root.read(root.previous());
    }

    void nextDay() {
        clock.advance(Duration.ofDays(1));
    }

    @Override
    public void close() {
        molit.close();
        juso.close();
        codegos.forEach(FakeCodego::close);
    }
}
