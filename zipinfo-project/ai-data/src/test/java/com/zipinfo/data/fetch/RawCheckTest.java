package com.zipinfo.data.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zipinfo.data.Stop;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 받은 원문 확인(파이썬 Snapshot.check를 옮김, 3단계 설계 b판 3.3)과 raw.zip 묶기. */
class RawCheckTest {
    static final List<String> APIS = List.of("apt_trade");
    static final List<String> CODES = List.of("11000", "12000");
    static final List<String> MONTHS = List.of("202601");

    @TempDir
    Path tmp;

    static void page(Path dir, String code, String ym, int p, long total, int items) throws IOException {
        Fetcher.writeGz(dir.resolve("raw/apt_trade/" + code + "/" + ym + "_p" + p + ".xml.gz"), FakeMolit.pageXml(total, items, code));
    }

    static void done(Path dir, String code, String ym, String text) throws IOException {
        Path d = dir.resolve("raw/apt_trade/" + code + "/" + ym + ".done");
        Files.createDirectories(d.getParent());
        Files.writeString(d, text, StandardCharsets.UTF_8);
    }

    /** 두 묶음 모두 맞는 받기 폴더. */
    Path good() throws IOException {
        Path dir = tmp.resolve("fetch");
        page(dir, "11000", "202601", 1, 3, 3);
        done(dir, "11000", "202601", "3\n");
        page(dir, "12000", "202601", 1, 1500, 1000);
        page(dir, "12000", "202601", 2, 1500, 500);
        done(dir, "12000", "202601", "1500\r\n");
        Files.writeString(dir.resolve("manifest.csv"), "time,api\r\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("calls.log"), "2026-12-03,apt_trade\n", StandardCharsets.UTF_8);
        Files.createDirectories(dir.resolve("errors/apt_trade"));
        Files.writeString(dir.resolve("errors/apt_trade/x.xml.gz"), "x", StandardCharsets.UTF_8);
        return dir;
    }

    RawCheck.Result check(Path dir) throws IOException {
        Path zip = tmp.resolve("raw.zip");
        RawPacker.pack(dir, "v20261203-030000", Instant.parse("2026-12-02T18:00:00Z"), zip);
        return RawCheck.check(zip, APIS, CODES, MONTHS);
    }

    static List<String> kinds(RawCheck.Result r) {
        List<String> out = new ArrayList<>();
        for (RawCheck.Problem p : r.problems()) {
            out.add(p.kind());
        }
        return out;
    }

    @Test
    void aGoodFolderHasNoProblemsAndThePackLooksLikeTheSnapshot() throws Exception {
        RawCheck.Result r = check(good());
        assertEquals(List.of(), kinds(r));
        assertEquals("묶음(기대) 2, 묶음(응답 있음) 2, 묶음(완료 표시) 2, 응답 쪽 3, 거래 1503, 묶음 밖 응답 묶음 0, "
                + "묶음 밖 완료 표시 0, raw 아래 다른 파일 0, 문제 0", r.summaryLine());
        List<String> names = new ArrayList<>();
        try (ZipFile zf = new ZipFile(tmp.resolve("raw.zip").toFile())) {
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                names.add(e.getName() + (e.getName().endsWith(".gz") ? (e.getMethod() == ZipEntry.STORED ? " S" : " D") : ""));
            }
            try (InputStream in = zf.getInputStream(zf.getEntry("v20261203-030000/manifest.csv"))) {
                assertEquals("time,api\r\n", new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertEquals(List.of("v20261203-030000/calls.log", "v20261203-030000/manifest.csv",
                "v20261203-030000/raw/apt_trade/11000/202601.done", "v20261203-030000/raw/apt_trade/11000/202601_p1.xml.gz S",
                "v20261203-030000/raw/apt_trade/12000/202601.done", "v20261203-030000/raw/apt_trade/12000/202601_p1.xml.gz S",
                "v20261203-030000/raw/apt_trade/12000/202601_p2.xml.gz S"), names, "errors/는 넣지 않는다");
    }

    @Test
    void eachProblemIsCounted() throws Exception {
        Path dir = good();
        Files.delete(dir.resolve("raw/apt_trade/11000/202601.done"));
        assertEquals(List.of(RawCheck.NO_DONE), kinds(check(dir)));

        dir = good();
        Files.delete(dir.resolve("raw/apt_trade/12000/202601_p1.xml.gz"));
        assertEquals(List.of(RawCheck.GAP, RawCheck.SUM, RawCheck.DONE_COUNT), kinds(check(dir)));

        dir = good();
        Files.delete(dir.resolve("raw/apt_trade/11000/202601_p1.xml.gz"));
        assertEquals(List.of(RawCheck.NO_PAGE), kinds(check(dir)));

        dir = good();
        page(dir, "12000", "202601", 2, 1501, 500);
        assertEquals(List.of(RawCheck.TOTALS), kinds(check(dir)));

        dir = good();
        page(dir, "11000", "202601", 1, 4, 3);
        done(dir, "11000", "202601", "3\n");
        assertEquals(List.of(RawCheck.SUM), kinds(check(dir)));

        dir = good();
        done(dir, "11000", "202601", "4\n");
        assertEquals(List.of(RawCheck.DONE_COUNT), kinds(check(dir)));
    }

    @Test
    void filesOutsideTheWantedBundlesAreAProblemInJava() throws Exception {
        Path dir = good();
        page(dir, "13000", "202601", 1, 1, 1);
        RawCheck.Result r = check(dir);
        assertEquals(List.of("묶음 밖 파일"), kinds(r), "파이썬은 셈만 하고 문제로 치지 않았다(자바가 더 엄격)");
        assertNull(r.problems().get(0).key());
        assertTrue(r.summaryLine().contains("묶음 밖 응답 묶음 1"));

        dir = good();
        Files.writeString(dir.resolve("raw/apt_trade/11000/note.txt"), "x", StandardCharsets.UTF_8);
        assertTrue(check(dir).summaryLine().contains("raw 아래 다른 파일 1"));
    }

    @Test
    void brokenDoneOrPageStops() throws Exception {
        Path dir = good();
        done(dir, "11000", "202601", "3");
        assertThrows(Stop.class, () -> check(dir), "줄끝 없는 .done");
        Path dir2 = good();
        Fetcher.writeGz(dir2.resolve("raw/apt_trade/11000/202601_p1.xml.gz"), "<html/>".getBytes(StandardCharsets.UTF_8));
        Stop s = assertThrows(Stop.class, () -> check(dir2));
        assertTrue(s.getMessage().contains("response가 아니다"), s.getMessage());
    }

    @Test
    void onlyTotalCountProblemsAreRefetched() throws Exception {
        Path dir = good();
        page(dir, "12000", "202601", 2, 1501, 500);
        RawCheck.Result r = check(dir);
        assertEquals(List.of(new Fetcher.Key("apt_trade", "12000", "202601")),
                com.zipinfo.data.version.VersionMaker.refetchable(r));
        Path dir2 = good();
        Files.delete(dir2.resolve("raw/apt_trade/11000/202601.done"));
        assertNull(com.zipinfo.data.version.VersionMaker.refetchable(check(dir2)), "완료 표시 없음은 다시 받기로 풀지 않는다");
    }
}
