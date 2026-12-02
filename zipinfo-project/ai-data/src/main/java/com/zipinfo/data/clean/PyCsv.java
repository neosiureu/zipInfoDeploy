package com.zipinfo.data.clean;

import com.zipinfo.data.Stop;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 파이썬 csv 모듈(excel 꼴)과 같은 바이트로 쓰고 같은 칸으로 읽는다(설계 b판 2.3 5).
 * <ul>
 * <li>쓰기(picker common.write_csv): UTF-8(BOM 없음), 줄끝 LF. 쉼표·큰따옴표·CR·LF가 든 칸만 큰따옴표로 싸고 안의 큰따옴표는 둘로 쓴다.
 *     null은 빈 칸이다. 칸 하나뿐인 빈 줄은 {@code ""}다.</li>
 * <li>읽기(csv.reader, strict 아님): CPython _csv.c의 상태 기계를 옮겼다. 빈 줄은 건너뛴다.
 *     따옴표 안의 줄바꿈은 칸의 글이다. 따옴표 칸 뒤에 다른 글이 오면 그대로 붙인다.</li>
 * </ul>
 */
public final class PyCsv implements Closeable {
    private final Writer w;

    private PyCsv(Writer w) {
        this.w = w;
    }

    /** 새 파일에 쓴다. 파일이 이미 있으면 멈춘다(덮어쓰지 않는다). */
    public static PyCsv create(Path path) throws IOException {
        return new PyCsv(new BufferedWriter(new java.io.OutputStreamWriter(
                Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)), 1 << 16));
    }

    public void row(List<?> cells) {
        try {
            w.write(line(cells));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 한 줄의 글(줄끝 LF 포함). */
    public static String line(List<?> cells) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append(field(cells.get(i)));
        }
        if (b.length() == 0 && !cells.isEmpty()) {
            b.append("\"\"");
        }
        return b.append('\n').toString();
    }

    static String field(Object v) {
        String s = v == null ? "" : v.toString();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ',' || c == '"' || c == '\r' || c == '\n') {
                return '"' + s.replace("\"", "\"\"") + '"';
            }
        }
        return s;
    }

    @Override
    public void close() throws IOException {
        w.close();
    }

    // ------------------------------------------------------------------ 읽기

    /** 파일 전체를 UTF-8로 읽어(잘못된 바이트면 멈춤) 줄 목록으로. 첫 줄이 머리줄이다. 파일이 비었으면 빈 목록. */
    public static List<List<String>> readAll(Path path) throws IOException {
        return parse(decode(Files.readAllBytes(path), path.getFileName().toString()));
    }

    static String decode(byte[] data, String name) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            throw new Stop(name + ": UTF-8이 아니다");
        }
    }

    private enum St { START_RECORD, START_FIELD, IN_FIELD, IN_QUOTED_FIELD, QUOTE_IN_QUOTED_FIELD, EAT_CRNL }

    /** 파이썬 csv 모듈의 칸 크기 한도(field_size_limit 기본값). 넘으면 파이썬처럼 멈춘다. */
    static final int FIELD_LIMIT = 131072;

    /**
     * 파이썬 list(csv.reader(io.StringIO(text, newline="")))와 같은 줄들(CPython Reader_iternext·parse_process_char).
     * 글을 \r\n·\r·\n 끝의 줄로 나눠(줄끝 포함) 한 글자씩 넣고, 줄마다 끝에 EOL을 넣는다. 빈 줄은 빈 목록이다.
     */
    public static List<List<String>> parse(String text) {
        List<String> lines = new ArrayList<>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            int end = i;
            while (end < n && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
                end++;
            }
            if (end < n) {
                end += (text.charAt(end) == '\r' && end + 1 < n && text.charAt(end + 1) == '\n') ? 2 : 1;
            }
            lines.add(text.substring(i, end));
            i = end;
        }
        List<List<String>> rows = new ArrayList<>();
        Reader r = new Reader();
        int li = 0;
        while (true) {
            r.reset();
            do {
                if (li >= lines.size()) {
                    if (r.field.length() != 0 || r.st == St.IN_QUOTED_FIELD) {
                        r.save();
                        rows.add(r.fields);
                    }
                    return rows;
                }
                String line = lines.get(li++);
                for (int k = 0; k < line.length(); k++) {
                    r.process(line.charAt(k), false);
                }
                r.process((char) 0, true);
            } while (r.st != St.START_RECORD);
            rows.add(r.fields);
        }
    }

    private static final class Reader {
        List<String> fields;
        final StringBuilder field = new StringBuilder();
        St st;

        void reset() {
            fields = new ArrayList<>();
            field.setLength(0);
            st = St.START_RECORD;
        }

        void save() {
            fields.add(field.toString());
            field.setLength(0);
        }

        void add(char c) {
            if (field.length() >= FIELD_LIMIT) {
                throw new Stop("CSV: 칸이 파이썬 csv의 크기 한도보다 크다");
            }
            field.append(c);
        }

        void process(char c, boolean eol) {
            boolean nl = !eol && (c == '\n' || c == '\r');
            switch (st) {
                case START_RECORD -> {
                    if (eol) {
                        return;
                    }
                    if (nl) {
                        st = St.EAT_CRNL;
                        return;
                    }
                    st = St.START_FIELD;
                    startField(c, false);
                }
                case START_FIELD -> startField(c, eol);
                case IN_FIELD -> {
                    if (eol || nl) {
                        save();
                        st = eol ? St.START_RECORD : St.EAT_CRNL;
                    } else if (c == ',') {
                        save();
                        st = St.START_FIELD;
                    } else {
                        add(c);
                    }
                }
                case IN_QUOTED_FIELD -> {
                    if (eol) {
                        return;
                    }
                    if (c == '"') {
                        st = St.QUOTE_IN_QUOTED_FIELD;
                    } else {
                        add(c);
                    }
                }
                case QUOTE_IN_QUOTED_FIELD -> {
                    if (!eol && c == '"') {
                        add(c);
                        st = St.IN_QUOTED_FIELD;
                    } else if (!eol && c == ',') {
                        save();
                        st = St.START_FIELD;
                    } else if (eol || nl) {
                        save();
                        st = eol ? St.START_RECORD : St.EAT_CRNL;
                    } else {
                        add(c);
                        st = St.IN_FIELD;
                    }
                }
                case EAT_CRNL -> {
                    if (eol) {
                        st = St.START_RECORD;
                    } else if (!nl) {
                        throw new Stop("CSV: 따옴표 밖의 줄바꿈 뒤에 글이 있다");
                    }
                }
            }
        }

        private void startField(char c, boolean eol) {
            boolean nl = !eol && (c == '\n' || c == '\r');
            if (eol || nl) {
                save();
                st = eol ? St.START_RECORD : St.EAT_CRNL;
            } else if (c == '"') {
                st = St.IN_QUOTED_FIELD;
            } else if (c == ',') {
                save();
            } else {
                add(c);
                st = St.IN_FIELD;
            }
        }
    }
}
