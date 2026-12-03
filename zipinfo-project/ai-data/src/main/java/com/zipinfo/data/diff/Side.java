package com.zipinfo.data.diff;

import com.zipinfo.data.Stop;
import com.zipinfo.data.version.Root;
import com.zipinfo.data.version.VersionInfo;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;

/** 대는 한쪽: 다 만든 판(원문과 다섯 파일) 또는 멈춘 make의 .part(원문만). 읽기만 한다. */
final class Side {
    final String id;
    final String label;
    final Path dir;
    final boolean complete;
    final VersionInfo info;
    final Path raw;

    private Side(String id, String label, Path dir, boolean complete, VersionInfo info, Path raw) {
        this.id = id;
        this.label = label;
        this.dir = dir;
        this.complete = complete;
        this.info = info;
        this.raw = raw;
    }

    /** 다 만든 판이면 raw.zip을 version.txt와 대 본 뒤 쓴다. 없으면 .part의 raw.zip(멈춘 make)을 쓴다. 둘 다 없으면 멈춘다. */
    static Side of(Root root, String id, String label) throws IOException {
        Path v = root.version(id);
        if (Files.isRegularFile(v.resolve(VersionInfo.NAME))) {
            VersionInfo info;
            try {
                info = VersionInfo.read(v.resolve(VersionInfo.NAME));
            } catch (IOException e) {
                throw new Stop(label + " 판 " + id + ": " + e.getMessage());
            }
            if (!id.equals(info.id())) {
                throw new Stop(label + " 판 " + id + ": " + VersionInfo.NAME + "의 판 ID가 폴더 이름과 다르다");
            }
            try {
                info.verify(v, List.of("raw.zip"));
            } catch (IOException e) {
                throw new Stop(label + " 판 " + id + ": " + e.getMessage());
            }
            return new Side(id, label, v, true, info, v.resolve("raw.zip"));
        }
        Path p = root.part(id);
        if (Files.isRegularFile(p.resolve("raw.zip"))) {
            return new Side(id, label, p, false, null, p.resolve("raw.zip"));
        }
        throw new Stop("그런 판이 없다(list로 본다): " + id);
    }

    String describe() {
        if (!complete) {
            return "멈춘 make의 .part(원문만 댄다. version.txt가 없어 해시는 대지 않는다)";
        }
        return "다 만든 판 | " + info.fields.getOrDefault("명령", "?") + " | 받은 시각 "
                + info.fields.getOrDefault("받은 시각", "-").replace('\t', '~') + " | 창 " + info.fields.getOrDefault("창", "?");
    }

    boolean has(String name) {
        return info != null && info.files.containsKey(name);
    }

    /**
     * 판 파일을 연다. 그 이름이 있으면 그대로, 없고 name.gz가 있으면(보관 정리로 줄인 판) 풀어서 읽는다.
     * 읽은(푼) 바이트로 SHA-256과 크기를 재고, {@link Opened#finish()}에서 version.txt와 댄다.
     */
    Opened open(String name) throws IOException {
        if (info == null || !info.files.containsKey(name)) {
            throw new Stop(label + " 판 " + id + ": " + VersionInfo.NAME + "에 " + name + "이 없다");
        }
        Path plain = dir.resolve(name);
        Path gz = dir.resolve(name + ".gz");
        InputStream in;
        if (Files.isRegularFile(plain)) {
            in = Files.newInputStream(plain);
        } else if (Files.isRegularFile(gz)) {
            in = new GZIPInputStream(Files.newInputStream(gz), 1 << 16);
        } else {
            throw new Stop(label + " 판 " + id + "에 " + name + "이 없다");
        }
        return new Opened(name, in);
    }

    /** 연 판 파일 하나. 다 읽은 뒤 finish()를 불러야 해시를 댄다. */
    final class Opened implements Closeable {
        private final String name;
        private final MessageDigest md;
        private final Counting counter;
        private final DigestInputStream in;

        private Opened(String name, InputStream raw) {
            this.name = name;
            try {
                this.md = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
            this.counter = new Counting(raw);
            this.in = new DigestInputStream(counter, md);
        }

        CsvRows rows() {
            return new CsvRows(new InputStreamReader(in, StandardCharsets.UTF_8));
        }

        byte[] readAll() throws IOException {
            return in.readAllBytes();
        }

        /** 남은 바이트를 마저 읽고 크기와 SHA-256을 version.txt와 댄다. 다르면 멈춘다. */
        void finish() throws IOException {
            byte[] buf = new byte[1 << 16];
            while (in.read(buf) >= 0) {
                // 남은 것을 마저 읽는다
            }
            VersionInfo.FileSum want = info.files.get(name);
            String got = HexFormat.of().withUpperCase().formatHex(md.digest());
            if (counter.count != want.bytes() || !got.equalsIgnoreCase(want.sha256())) {
                throw new Stop(label + " 판 " + id + "의 " + name + "이 " + VersionInfo.NAME + "와 다르다(크기나 SHA-256)");
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static final class Counting extends FilterInputStream {
        long count;

        Counting(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) {
            throw new UnsupportedOperationException("건너뛰지 않는다(해시를 재는 중)");
        }
    }
}
