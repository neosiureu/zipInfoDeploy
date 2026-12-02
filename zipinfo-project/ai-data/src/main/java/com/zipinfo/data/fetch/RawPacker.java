package com.zipinfo.data.fetch;

import com.zipinfo.data.FileOps;
import com.zipinfo.data.clean.PyText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 받기 폴더를 raw.zip으로 묶는다(3단계 설계 b판 2.1·3.3). 꼴은 snapshot_T.zip과 같다: 맨 위 폴더 하나 아래
 * {@code manifest.csv}, {@code calls.log}, {@code raw/...}. {@code errors/}는 넣지 않는다.
 * 차례(코드 포인트)와 시각을 고정하지만, 같은 바이트는 같은 기계·같은 JDK 안에서만 기대한다(상대 보탬 5). 시험은 푼 바이트로 댄다.
 */
public final class RawPacker {
    private RawPacker() {}

    /** raw 아래에 남은 쓰다 만 파일(.part)을 지운다. 이어받기 전과 묶기 전에 부른다. 지운 수를 낸다. */
    public static int cleanStray(Path dir) throws IOException {
        Path raw = dir.resolve("raw");
        if (!Files.isDirectory(raw)) {
            return 0;
        }
        int n = 0;
        try (var w = Files.walk(raw)) {
            for (Path p : w.filter(Files::isRegularFile).toList()) {
                if (p.getFileName().toString().endsWith(".part")) {
                    FileOps.retry(() -> Files.delete(p));
                    n++;
                }
            }
        }
        return n;
    }

    public static void pack(Path dir, String top, Instant stamp, Path zip) throws IOException {
        cleanStray(dir);
        List<String> names = new ArrayList<>();
        for (String f : List.of("manifest.csv", "calls.log")) {
            if (Files.isRegularFile(dir.resolve(f))) {
                names.add(f);
            }
        }
        Path raw = dir.resolve("raw");
        if (Files.isDirectory(raw)) {
            try (var w = Files.walk(raw)) {
                for (Path p : w.filter(Files::isRegularFile).toList()) {
                    names.add(dir.relativize(p).toString().replace('\\', '/'));
                }
            }
        }
        names.sort(PyText.CODE_POINTS);
        Path tmp = zip.resolveSibling(zip.getFileName() + ".part");
        Files.deleteIfExists(tmp);
        FileTime t = FileTime.from(stamp);
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(tmp))) {
            for (String n : names) {
                byte[] data = Files.readAllBytes(dir.resolve(n));
                ZipEntry e = new ZipEntry(top + "/" + n);
                e.setLastModifiedTime(t);
                if (n.endsWith(".gz")) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    e.setMethod(ZipEntry.STORED);
                    e.setSize(data.length);
                    e.setCompressedSize(data.length);
                    e.setCrc(crc.getValue());
                } else {
                    e.setMethod(ZipEntry.DEFLATED);
                }
                z.putNextEntry(e);
                z.write(data);
                z.closeEntry();
            }
        }
        FileOps.retry(() -> Files.move(tmp, zip, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
    }
}
