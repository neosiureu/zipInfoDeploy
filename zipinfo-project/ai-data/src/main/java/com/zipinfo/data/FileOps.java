package com.zipinfo.data;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Comparator;

/** 폴더 이름 바꾸기·지우기(2단계 Main에서 옮김). 3단계 판 명령도 같은 것을 쓴다. */
public final class FileOps {
    private FileOps() {}

    public interface FileStep {
        void run() throws IOException;
    }

    public static final int TRIES = 20;

    /**
     * 폴더 이름 바꾸기와 지우기. Windows에서는 다른 프로그램(바이러스 검사 같은 것)이 방금 쓴 파일을 잠깐 잡고 있으면
     * 거절될 수 있어, 0.5초씩 쉬며 스무 번(10초)까지 다시 한다. 없는 파일, 이미 있는 이름, 원자 이동 못 함은 바로 멈춘다.
     */
    public static void retry(FileStep step) throws IOException {
        for (int i = 1; ; i++) {
            try {
                step.run();
                return;
            } catch (NoSuchFileException | FileAlreadyExistsException | AtomicMoveNotSupportedException e) {
                throw e;
            } catch (FileSystemException e) {
                if (i >= TRIES) {
                    throw e;
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** 폴더를 통째로 지운다(없으면 그냥 지나간다). */
    public static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                retry(() -> Files.deleteIfExists(p));
            }
        }
    }

    /** 멈춘 일이 남긴 폴더를 지운다. 지우기가 실패하면 원래 예외에 붙인다(원래 예외를 가리지 않는다). */
    public static void cleanupAfter(Path dir, Throwable original) {
        try {
            deleteTree(dir);
        } catch (IOException | RuntimeException e) {
            original.addSuppressed(e);
        }
    }
}
