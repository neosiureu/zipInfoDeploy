package com.zipinfo.data.version;

import com.zipinfo.ai.data.Window;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 판 하나를 실험 폴더에 바이트 그대로 얼린다(실제 자료 층 5-3 설계 c판 5절).
 * {@code freeze --root <자료 뿌리> --experiment <폴더> --data v2 [--id <판 ID>]}
 * <ul>
 * <li>얼리는 것: version.txt의 파일 줄(raw.zip, 다섯 파일, juso_jibun.csv), version.txt 자신, 새로 쓰는 window.txt.
 *     보관 정리로 줄인 판(다섯 파일의 .gz)이면 풀어서 쓴다(판 폴더는 고치지 않는다). 파일마다 version.txt의 크기·SHA-256과 댄다.</li>
 * <li>window.txt는 한 줄 '창 잠정길이'다(보기: 202312~202611 3). 잠정 길이는 규칙 값 VersionWindow.PROV_MONTHS다.</li>
 * <li>쓰는 곳: &lt;experiment&gt;/prep/out/&lt;판&gt;/와 해시 목록 &lt;experiment&gt;/prep/expected_&lt;판&gt;.txt. 둘 가운데 하나라도 있으면
 *     아무것도 쓰지 않고 멈춘다. &lt;판&gt;.part에 다 쓰고 대 본 뒤 이름을 바꾸고, 해시 목록은 그 뒤 임시 파일 → 이름 바꾸기로 쓴다.
 *     앞의 freeze가 남긴 &lt;판&gt;.part는 지우고 새로 쓴다(이름을 바꾸기 전이라 쓰인 적이 없다).</li>
 * <li>자료 뿌리 잠금을 쥔다(make의 보관 정리와 겹치지 않게). 화면에는 판 ID, 창, 잠정 길이, 파일 이름·해시·크기만 낸다.</li>
 * </ul>
 */
public final class Freeze {
    /** 자료 판 이름: v2, v3, …(하네스 RunSettings.DATA, 파이썬 prep.window.DATA와 같다). */
    static final Pattern DATA = Pattern.compile("v(?:[2-9]|[1-9][0-9]+)");

    private Freeze() {}

    public static int run(Root root, Path experiment, String data, String id, PrintStream out) throws IOException {
        if (data == null || !DATA.matcher(data).matches()) {
            throw new Stop("--data는 v2·v3 같은 자료 판 이름이다(v1은 얼리지 않는다): " + data);
        }
        Path outRoot = experiment.resolve("prep/out");
        Path dir = outRoot.resolve(data);
        Path part = outRoot.resolve(data + ".part");
        Path list = experiment.resolve("prep").resolve("expected_" + data + ".txt");
        try (RootLock l = RootLock.take(root.dir)) {
            String vid = id != null ? id : root.read(root.current());
            if (vid == null) {
                throw new Stop("지금 판이 없다(--id로 얼릴 판을 준다)");
            }
            if (!Root.ID.matcher(vid).matches()) {
                throw new Stop("판 ID 꼴이 다르다: " + vid);
            }
            Path v = root.version(vid);
            if (!Files.isRegularFile(v.resolve(VersionInfo.NAME))) {
                throw new Stop("다 만든 판이 아니다: " + vid);
            }
            if (Files.exists(dir) || Files.exists(list)) {
                throw new Stop("이미 있다(덮어쓰지 않는다): prep/out/" + data + " 또는 prep/expected_" + data + ".txt");
            }
            VersionInfo info = VersionInfo.read(v.resolve(VersionInfo.NAME));
            if (!"완료".equals(info.fields.get("상태"))) {
                throw new Stop("다 만든 판이 아니다(상태 " + info.fields.get("상태") + "): " + vid);
            }
            Window w = VersionWindow.of(info);
            int n = VersionWindow.PROV_MONTHS;
            String windowLine = VersionWindow.text(w) + " " + n;
            out.println("얼릴 판 " + vid + " | 창 " + VersionWindow.text(w) + " | 잠정 " + n + "달 " + provFrom(w, n) + "~" + w.last()
                    + " | 파일 " + info.files.size() + "개와 version.txt, window.txt → prep/out/" + data);
            if (Files.exists(part)) {
                FileOps.deleteTree(part);
                out.println("앞의 freeze가 남긴 " + data + ".part를 지우고 새로 쓴다");
            }
            List<String> names = new ArrayList<>(info.files.keySet());
            Files.createDirectories(part);
            try {
                for (Map.Entry<String, VersionInfo.FileSum> e : info.files.entrySet()) {
                    copy(v, e.getKey(), part.resolve(e.getKey()));
                }
                info.verify(part, names);
                Files.copy(v.resolve(VersionInfo.NAME), part.resolve(VersionInfo.NAME));
                Files.writeString(part.resolve(VersionWindow.FILE), windowLine + "\n", StandardCharsets.UTF_8);
                Fsync.tree(part);
                FileOps.retry(() -> Files.move(part, dir, StandardCopyOption.ATOMIC_MOVE));
                Fsync.dir(outRoot);
            } catch (IOException e) {
                FileOps.cleanupAfter(part, e);
                throw new Stop("얼리지 못했다(" + e.getMessage() + "). " + data + ".part를 지웠고 아무것도 남기지 않았다");
            } catch (RuntimeException e) {
                FileOps.cleanupAfter(part, e);
                throw e;
            }
            names.add(VersionInfo.NAME);
            names.add(VersionWindow.FILE);
            StringBuilder b = new StringBuilder();
            b.append("# 실제 자료 층 5-3 얼린 자료 판 ").append(data).append(": 판 ").append(vid).append(", 창 ").append(VersionWindow.text(w))
                    .append(", 잠정 ").append(n).append("달(window.txt). freeze가 썼다.\n");
            b.append("# SHA-256, 파일(prep/out/").append(data).append("/), 바이트. 파일은 git 밖이고 이 목록만 커밋한다.\n");
            List<String> lines = new ArrayList<>();
            for (String name : names) {
                Path p = dir.resolve(name);
                String line = ReplayBuild.sha256(p) + "  " + name + "  " + Files.size(p);
                lines.add(line);
                b.append(line).append('\n');
            }
            Path tmp = list.resolveSibling(list.getFileName() + ".tmp");
            Files.writeString(tmp, b.toString(), StandardCharsets.UTF_8);
            Fsync.file(tmp);
            FileOps.retry(() -> Files.move(tmp, list, StandardCopyOption.ATOMIC_MOVE));
            for (String line : lines) {
                out.println(line);
            }
            out.println("해시 목록 prep/expected_" + data + ".txt를 썼다(파일 " + lines.size() + "개). 판 폴더는 고치지 않았다");
            return 0;
        }
    }

    /** 판 파일 하나를 복사한다. 그 이름이 없고 name.gz가 있으면(보관 정리로 줄인 판) 풀어서 쓴다. */
    static void copy(Path v, String name, Path dst) throws IOException {
        Path src = v.resolve(name);
        Path gz = v.resolve(name + ".gz");
        if (Files.isRegularFile(src)) {
            Files.copy(src, dst);
        } else if (Files.isRegularFile(gz) && ReplayBuild.OUT_FILES.contains(name)) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(gz), 1 << 16); OutputStream o = Files.newOutputStream(dst)) {
                in.transferTo(o);
            }
        } else {
            throw new IOException(name + "이 판 폴더에 없다");
        }
    }

    /** 잠정 첫 달(마지막 달에서 n달). */
    static String provFrom(Window w, int n) {
        int last = Integer.parseInt(w.last().substring(0, 4)) * 12 + Integer.parseInt(w.last().substring(4)) - 1 - (n - 1);
        return String.format("%04d%02d", last / 12, last % 12 + 1);
    }
}
