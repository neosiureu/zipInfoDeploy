package com.zipinfo.data.clean;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 파이썬 csv 모듈(3.11·3.12·3.13)이 낸 바이트·칸과 대는 시험(설계 b판 2.3 5). */
class PyCsvTest {
    @Test
    void writesLikePythonCsvWriter() {
        assertEquals("\"a\rb\",x\n", PyCsv.line(List.of("a\rb", "x")));
        assertEquals("\"a\nb\",x\n", PyCsv.line(List.of("a\nb", "x")));
        assertEquals("\"a,b\",x\n", PyCsv.line(List.of("a,b", "x")));
        assertEquals("\"a\"\"b\",x\n", PyCsv.line(List.of("a\"b", "x")));
        assertEquals(",x\n", PyCsv.line(List.of("", "x")));
        assertEquals("\"\"\n", PyCsv.line(List.of("")));
        assertEquals(" a ,x\n", PyCsv.line(List.of(" a ", "x")));
        assertEquals("a\tb,x\n", PyCsv.line(List.of("a\tb", "x")));
        assertEquals(",1\n", PyCsv.line(Arrays.asList(null, 1)));
        assertEquals("a b,x\n", PyCsv.line(List.of("a b", "x")));
    }

    @Test
    void readsLikePythonCsvReader() {
        assertEquals(List.of(List.of("a"), List.of(), List.of("b")), PyCsv.parse("a\n\nb\n"));
        assertEquals(List.of(List.of("a", "")), PyCsv.parse("a,\n"));
        assertEquals(List.of(List.of("a", "b")), PyCsv.parse("a,\"b"));
        assertEquals(List.of(List.of("xy")), PyCsv.parse("\"x\"y\n"));
        assertEquals(List.of(List.of("a", "b\nc", "d")), PyCsv.parse("a,\"b\nc\",d\n"));
        assertEquals(List.of(List.of()), PyCsv.parse("\r\n"));
        assertEquals(List.of(List.of("a"), List.of("b")), PyCsv.parse("a\rb\r\n"));
        assertEquals(List.of(List.of("")), PyCsv.parse("\""));
        assertEquals(List.of(List.of("a\"\"b", "c")), PyCsv.parse("a\"\"b,c\n"));
        assertEquals(List.of(List.of(" \"a\"", "b")), PyCsv.parse(" \"a\",b\n"));
        assertEquals(List.of(List.of("a", "b"), List.of("c")), PyCsv.parse("a,\"b\"\r\nc"));
        assertEquals(List.of(List.of("a"), List.of("b"), List.of("c")), PyCsv.parse("a\rb\nc"));
        assertEquals(List.of(), PyCsv.parse(""));
    }
}
