package com.zipinfo.data.version;

import com.zipinfo.data.FileOps;
import com.zipinfo.data.Stop;
import com.zipinfo.data.replay.ReplayBuild;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 판을 바꾸고 고르고 정리하는 일(3단계 설계 b판 2.2·2.4). make·import 끝과 use·release·prune·list 명령이 쓴다.
 * 바꾸는 일은 부르는 쪽이 자료 뿌리 잠금(RootLock)을 쥔 채 부른다. list만 읽기라 잠그지 않는다.
 */
public final class Versions {
    private Versions() {}

    /**
     * 지금 판을 id로 바꾼다. 차례: 판 파일의 해시를 version.txt와 다시 댄다(다르면 바꾸지 않는다) → 판 파일·판 폴더·versions
     * 폴더를 내린다 → previous(지금 판)를 쓴다 → current를 쓴다. 각 쓰기는 임시 파일 → 내림 → 이름 바꾸기 → 뿌리 폴더 내림이다.
     */
    public static void switchTo(Root root, String id) throws IOException {
        Path v = root.version(id);
        VersionInfo info = VersionInfo.read(v.resolve(VersionInfo.NAME));
        if (!id.equals(info.id())) {
            throw new IOException(VersionInfo.NAME + "의 판 ID가 폴더 이름과 다르다");
        }
        info.verify(v, null);
        Fsync.tree(v);
        Fsync.dir(root.versions());
        String old = root.read(root.current());
        if (old != null && !old.equals(id)) {
            root.write(root.previous(), old);
        }
        root.write(root.current(), id);
    }

    /** 되돌리기: hold를 두고 지금 판을 id로 바꾼다. 줄여 둔 판이면 먼저 푼다. */
    public static int use(Root root, String id, PrintStream out) throws IOException {
        if (!Root.ID.matcher(id).matches()) {
            throw new Stop("판 ID 꼴이 아니다");
        }
        if (!root.complete().contains(id)) {
            throw new Stop("그런 판이 없다(list로 본다): " + id);
        }
        Path v = root.version(id);
        int n = unzipFiles(v);
        if (n > 0) {
            out.println("줄여 둔 파일 " + n + "개를 풀었다");
        }
        VersionInfo.read(v.resolve(VersionInfo.NAME)).verify(v, null);
        root.write(root.hold(), id);
        switchTo(root, id);
        out.println("지금 판: " + id + " (hold를 두었다. make는 새 판을 만들기만 하고 바꾸지 않는다. release로 푼다)");
        return 0;
    }

    public static int release(Root root, PrintStream out) throws IOException {
        String h = root.read(root.hold());
        if (h == null) {
            out.println("hold가 없다");
            return 0;
        }
        root.remove(root.hold());
        out.println("hold를 지웠다(" + h + "). 다음 make부터 새 판으로 바꾼다");
        return 0;
    }

    /**
     * 보관 정리: 지금 판과 바로 앞 판은 그대로 둔다. 그 밖의 판은 28일이 지났으면 지우고, 아니면 다섯 파일을 gzip으로 줄인다.
     * .part는 최근 keepParts개만 둔다.
     */
    public static void prune(Root root, Clock clock, int keepDays, int keepParts, PrintStream out) throws IOException {
        String cur = root.read(root.current());
        String prev = root.read(root.previous());
        Instant cutoff = clock.instant().minus(Duration.ofDays(keepDays));
        int zipped = 0;
        for (String id : root.complete()) {
            if (id.equals(cur) || id.equals(prev)) {
                continue;
            }
            Path v = root.version(id);
            if (Root.idTime(id).isBefore(cutoff)) {
                FileOps.deleteTree(v);
                Fsync.dir(root.versions());
                out.println("정리: 판 " + id + "을 지웠다(" + keepDays + "일 지남)");
                continue;
            }
            zipped += zipFiles(v);
        }
        if (zipped > 0) {
            out.println("정리: 지난 판의 파일 " + zipped + "개를 gzip으로 줄였다");
        }
        List<String> parts = root.parts();
        for (int i = 0; i < parts.size() - keepParts; i++) {
            FileOps.deleteTree(root.part(parts.get(i)));
            out.println("정리: 멈춘 " + parts.get(i) + ".part를 지웠다(최근 " + keepParts + "개만 둔다)");
        }
    }

    /** 다섯 파일을 name.gz로 줄인다(임시 파일 → 내림 → 이름 바꾸기 → 원래 파일 지움). 줄인 수. */
    static int zipFiles(Path v) throws IOException {
        int n = 0;
        for (String name : ReplayBuild.OUT_FILES) {
            Path src = v.resolve(name);
            if (!Files.exists(src)) {
                continue;
            }
            Path gz = v.resolve(name + ".gz");
            Path tmp = v.resolve(name + ".gz.part");
            try (InputStream in = Files.newInputStream(src); OutputStream o = new GZIPOutputStream(Files.newOutputStream(tmp))) {
                in.transferTo(o);
            }
            Fsync.file(tmp);
            FileOps.retry(() -> Files.move(tmp, gz, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
            FileOps.retry(() -> Files.delete(src));
            n++;
        }
        Fsync.dir(v);
        return n;
    }

    /** 줄인 다섯 파일을 푼다. 푼 수. 해시는 부르는 쪽(switchTo)이 댄다. */
    static int unzipFiles(Path v) throws IOException {
        int n = 0;
        for (String name : ReplayBuild.OUT_FILES) {
            Path gz = v.resolve(name + ".gz");
            Path dst = v.resolve(name);
            if (Files.exists(dst) || !Files.exists(gz)) {
                continue;
            }
            Path tmp = v.resolve(name + ".part");
            try (InputStream in = new GZIPInputStream(Files.newInputStream(gz)); OutputStream o = Files.newOutputStream(tmp)) {
                in.transferTo(o);
            }
            Fsync.file(tmp);
            FileOps.retry(() -> Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE));
            FileOps.retry(() -> Files.delete(gz));
            n++;
        }
        Fsync.dir(v);
        return n;
    }

    /** 판 목록(읽기만). 수, 상태, 시각만 낸다. */
    public static int list(Root root, PrintStream out) throws IOException {
        String cur = root.read(root.current());
        String prev = root.read(root.previous());
        String hold = root.read(root.hold());
        out.println("지금 판: " + (cur == null ? "없음" : cur));
        out.println("바로 앞 판: " + (prev == null ? "없음" : prev));
        out.println("hold: " + (hold == null ? "없음" : hold));
        List<String> done = root.complete();
        out.println("판 " + done.size() + "개");
        for (String id : done) {
            Path v = root.version(id);
            VersionInfo info;
            try {
                info = VersionInfo.read(v.resolve(VersionInfo.NAME));
            } catch (IOException e) {
                out.println("- " + id + " | " + VersionInfo.NAME + "를 읽지 못했다");
                continue;
            }
            boolean zipped = Files.exists(v.resolve(ReplayBuild.OUT_FILES.get(0) + ".gz"));
            StringBuilder b = new StringBuilder("- " + id);
            if (id.equals(cur)) {
                b.append(" [지금]");
            }
            if (id.equals(prev)) {
                b.append(" [앞]");
            }
            if (zipped) {
                b.append(" [줄임]");
            }
            b.append(" | ").append(info.fields.getOrDefault("명령", "?")).append(" | 창 ").append(info.fields.getOrDefault("창", "-"))
                    .append(" | 받은 시각 ").append(info.fields.getOrDefault("받은 시각", "-").replace('\t', '~'));
            out.println(b);
        }
        List<String> parts = root.parts();
        if (!parts.isEmpty()) {
            out.println(".part " + parts.size() + "개");
        }
        for (String id : parts) {
            Path f = root.failed(id);
            Path st = root.part(id).resolve(VersionMaker.STATE);
            String what;
            if (Files.exists(f)) {
                what = "멈춤(이어 받지 않음, failed/" + id + ".txt)";
            } else if (Files.exists(st)) {
                what = "이어받기 대기: " + Files.readString(st, StandardCharsets.UTF_8).strip();
            } else {
                what = "만드는 중이거나 끝나지 못함";
            }
            Path wf = root.part(id).resolve(VersionWindow.FILE);
            String win = Files.exists(wf) ? Files.readString(wf, StandardCharsets.UTF_8).strip() : "기록 없음";
            out.println("- " + id + ".part | 창 " + win + " | " + what);
        }
        return 0;
    }
}
