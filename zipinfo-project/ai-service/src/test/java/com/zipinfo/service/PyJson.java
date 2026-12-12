package com.zipinfo.service;

import java.util.List;
import java.util.Map;

/**
 * 파이썬 {@code json.dumps(x, ensure_ascii=False, indent=1)}와 같은 글(prep write_model_input의 꼴). 시험에서만 쓴다.
 * 맵·목록·글·정수만 다룬다. 바이트가 같은지는 prep이 적은 해시로 본다. 꼴을 잘못 옮기면 해시가 달라 시험이 떨어질 뿐, 잘못 지나지는 않는다.
 */
public final class PyJson {
    private PyJson() {}

    public static String dumps(Object x) {
        StringBuilder b = new StringBuilder();
        write(b, x, 0);
        return b.toString();
    }

    private static void write(StringBuilder b, Object x, int level) {
        if (x instanceof Map<?, ?> m) {
            if (m.isEmpty()) {
                b.append("{}");
                return;
            }
            b.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                b.append(" ".repeat(level + 1));
                string(b, (String) e.getKey());
                b.append(": ");
                write(b, e.getValue(), level + 1);
                b.append(++i < m.size() ? ",\n" : "\n");
            }
            b.append(" ".repeat(level)).append('}');
        } else if (x instanceof List<?> l) {
            if (l.isEmpty()) {
                b.append("[]");
                return;
            }
            b.append("[\n");
            for (int i = 0; i < l.size(); i++) {
                b.append(" ".repeat(level + 1));
                write(b, l.get(i), level + 1);
                b.append(i + 1 < l.size() ? ",\n" : "\n");
            }
            b.append(" ".repeat(level)).append(']');
        } else if (x instanceof String s) {
            string(b, s);
        } else if (x instanceof Long || x instanceof Integer) {
            b.append(x);
        } else {
            throw new IllegalArgumentException("다루지 않는 값");
        }
    }

    private static void string(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                case '\b' -> b.append("\\b");
                case '\f' -> b.append("\\f");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        b.append('"');
    }
}
