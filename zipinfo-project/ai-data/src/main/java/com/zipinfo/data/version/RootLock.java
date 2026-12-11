package com.zipinfo.data.version;

import com.zipinfo.data.Stop;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 자료 뿌리 잠금(3단계 설계 b판 3.2, 상대 보탬 1·b판 검토): {@code <자료 뿌리>/make.lock}을 OS 잠금(FileChannel.tryLock)으로 잡는다.
 * 자료 뿌리를 바꾸는 명령(make, import, use, release, prune)이 모두 이 안에서 돈다. 잡혀 있으면 기다리지 않고 멈춘다.
 * 프로세스가 죽으면(OOM, 재부팅) OS가 풀어 준다. 파일이 있는지만 보는 잠금은 쓰지 않는다(파일은 늘 남아 있다).
 */
public final class RootLock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;

    private RootLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    public static RootLock take(Path root) throws IOException {
        Files.createDirectories(root);
        FileChannel ch = FileChannel.open(root.resolve("make.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock l;
        try {
            l = ch.tryLock();
        } catch (OverlappingFileLockException e) {
            l = null;
        } catch (IOException | RuntimeException e) {
            ch.close();
            throw e;
        }
        if (l == null) {
            ch.close();
            throw Stop.of("LOCK", "다른 명령이 자료 뿌리를 쓰고 있다(make.lock이 잡혀 있다). 그 명령이 끝난 뒤 다시 친다");
        }
        return new RootLock(ch, l);
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            channel.close();
        }
    }

    /** 시험용: 다른 JVM에서 잠금을 잡고 LOCKED를 낸 뒤 죽을 때까지 쥔다(로캘과 상관없게 ASCII로 낸다). 인자는 자료 뿌리. */
    public static void main(String[] args) throws Exception {
        try (RootLock l = take(Path.of(args[0]))) {
            System.out.println("LOCKED");
            System.out.flush();
            Thread.sleep(Long.MAX_VALUE);
        }
    }
}
