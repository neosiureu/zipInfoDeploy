package com.zipinfo.data.diff;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;

/**
 * 파이썬 csv 모듈이 쓴 글(UTF-8, LF, 큰따옴표)을 한 줄씩 읽는다(따옴표 안의 줄바꿈 포함).
 * ai-core {@code Csv.next}와 같은 규칙이다(그쪽은 패키지 안 함수라 ai-core를 고치지 않으려고 여기 따로 둔다).
 */
final class CsvRows {
    private final BufferedReader r;

    CsvRows(Reader r) {
        this.r = r instanceof BufferedReader br ? br : new BufferedReader(r, 1 << 16);
    }

    /** 다음 줄의 칸들. 끝이면 null. */
    List<String> next() throws IOException {
        List<String> out = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        int c;
        while ((c = r.read()) != -1) {
            any = true;
            char ch = (char) c;
            if (quoted) {
                if (ch == '"') {
                    r.mark(1);
                    int d = r.read();
                    if (d == '"') {
                        cell.append('"');
                    } else {
                        quoted = false;
                        if (d != -1) {
                            r.reset();
                        }
                    }
                } else {
                    cell.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                out.add(cell.toString());
                cell.setLength(0);
            } else if (ch == '\n') {
                out.add(cell.toString());
                return out;
            } else if (ch != '\r') {
                cell.append(ch);
            }
        }
        if (!any) {
            return null;
        }
        out.add(cell.toString());
        return out;
    }
}
