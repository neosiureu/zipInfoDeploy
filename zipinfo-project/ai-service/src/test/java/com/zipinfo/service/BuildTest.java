package com.zipinfo.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 빌드 표지(상대 검토, 7-1 중간 판): jar 셋 가운데 하나만 바뀌어도 표지가 바뀐다. 차례는 이름 차례다. 폴더가 섞이면 "폴더"다. */
class BuildTest {
    @Test
    void tagCoversAllThreeJars(@TempDir Path tmp) throws Exception {
        Path service = Files.write(tmp.resolve("ai-service-0.1.0.jar"), new byte[] {1, 2, 3});
        Path data = Files.write(tmp.resolve("ai-data-0.1.0.jar"), new byte[] {4, 5, 6});
        Path core = Files.write(tmp.resolve("ai-core-0.1.0.jar"), new byte[] {7, 8, 9});
        Build a = Build.of(List.of(service, data, core));
        String lines = Prints.sha256(new byte[] {7, 8, 9}) + "  ai-core-0.1.0.jar\n" + Prints.sha256(new byte[] {4, 5, 6})
                + "  ai-data-0.1.0.jar\n" + Prints.sha256(new byte[] {1, 2, 3}) + "  ai-service-0.1.0.jar\n";
        assertEquals(Prints.sha256(lines.getBytes(StandardCharsets.UTF_8)), a.tag(), "이름 차례로 이은 글의 SHA-256");
        assertEquals(a, Build.of(List.of(core, service, data)), "넣는 차례와 상관없다");
        Files.write(core, new byte[] {7, 8, 10});
        Build b = Build.of(List.of(service, data, core));
        assertNotEquals(a.tag(), b.tag(), "ai-core jar만 바뀌어도 표지가 바뀐다");
        assertEquals(a.parts().get(1), b.parts().get(1));
        assertTrue(b.screen().contains("ai-core-0.1.0.jar " + Prints.sha256(new byte[] {7, 8, 10}).substring(0, 8)));
        Path classes = Files.createDirectories(tmp.resolve("main"));
        assertEquals(Build.FOLDER, Build.of(List.of(service, data, classes)).tag(), "jar가 아니면 폴더");
    }
}
