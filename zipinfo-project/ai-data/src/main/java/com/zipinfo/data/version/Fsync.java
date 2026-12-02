package com.zipinfo.data.version;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * 디스크까지 내리기(3단계 설계 b판 2.2, 상대 보탬 2). 이름 바꾸기는 원자적이지만, 커널이 갑자기 멈추면 이름은 바뀌었는데
 * 내용이 덜 써진 판이 남을 수 있어 바꾸기 전에 파일과 폴더를 내린다. 폴더 fsync는 리눅스에서만 한다(윈도는 폴더를 열 수 없다).
 */
public final class Fsync {
    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private Fsync() {}

    public static void file(Path p) throws IOException {
        try (FileChannel ch = FileChannel.open(p, StandardOpenOption.WRITE)) {
            ch.force(true);
        }
    }

    public static void dir(Path d) throws IOException {
        if (WINDOWS) {
            return;
        }
        try (FileChannel ch = FileChannel.open(d, StandardOpenOption.READ)) {
            ch.force(true);
        }
    }

    /** 폴더 아래 파일 모두와 폴더들(깊은 것부터). */
    public static void tree(Path d) throws IOException {
        try (var w = Files.walk(d)) {
            for (Path p : w.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (Files.isDirectory(p)) {
                    dir(p);
                } else {
                    file(p);
                }
            }
        }
    }
}
