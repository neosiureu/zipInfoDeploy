package com.zipinfo.service;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * AI 일꾼의 들머리(7-1 설계 g판 3절).
 * <ul>
 * <li>{@code check --experiment <저장소 사본의 experiment> --root <자료 뿌리>}: 켜질 때 지킴만 하고 끝난다(읽기만, {@link Checks}).
 *     끝 코드 0은 켜도 된다(경고 줄을 낼 수 있다), 1은 켜면 안 된다, 2는 명령 꼴이 틀렸다.</li>
 * <li>{@code serve --experiment <…> --root <…> [--port 8701]}: 127.0.0.1 포트를 먼저 잡고, 지킴, 주소 파일 꼬리 고치기, 판 열기, 일 받기
 *     ({@link Serve}). 끌 때까지 돈다. 켜지지 않으면 1.</li>
 * </ul>
 * 화면에는 키·주소·지역 코드를 내지 않는다.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.exit(run(args, System.getenv(), System.out));
    }

    static int run(String[] args, Map<String, String> env, PrintStream out) {
        if (args.length == 0) {
            return usage(out);
        }
        Map<String, String> o = options(args);
        if (o == null) {
            return usage(out);
        }
        return switch (args[0]) {
            case "check" -> check(o, env, out);
            case "serve" -> serve(o, env, out);
            default -> usage(out);
        };
    }

    static int check(Map<String, String> o, Map<String, String> env, PrintStream out) {
        if (!o.containsKey("experiment") || !o.containsKey("root") || o.size() != 2) {
            return usage(out);
        }
        out.println(Build.current().screen());
        Checks.Report r = Checks.run(Path.of(o.get("experiment")), Path.of(o.get("root")), env);
        r.info().forEach(s -> out.println("지킴: " + s));
        r.warnings().forEach(s -> out.println("경고: " + s));
        r.problems().forEach(s -> out.println("멈춤: " + s));
        out.println(r.ok() ? "지킴 끝: 켜도 된다" : "지킴 끝: 켜면 안 된다");
        return r.ok() ? 0 : 1;
    }

    static int serve(Map<String, String> o, Map<String, String> env, PrintStream out) {
        if (!o.containsKey("experiment") || !o.containsKey("root") || o.size() > 3 || (o.size() == 3 && !o.containsKey("port"))) {
            return usage(out);
        }
        return Serve.main(o, env, out);
    }

    /** {@code --이름 값} 쌍. 꼴이 다르면 null. */
    static Map<String, String> options(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i < args.length; i += 2) {
            if (!args[i].startsWith("--") || i + 1 >= args.length || o.put(args[i].substring(2), args[i + 1]) != null) {
                return null;
            }
        }
        return o;
    }

    private static int usage(PrintStream out) {
        out.println("쓰는 법: check --experiment <experiment 폴더> --root <자료 뿌리>");
        out.println("        serve --experiment <experiment 폴더> --root <자료 뿌리> [--port 8701]");
        return 2;
    }
}
