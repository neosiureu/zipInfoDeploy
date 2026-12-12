package com.zipinfo.service;

import com.zipinfo.ai.data.AddressBook;
import com.zipinfo.ai.data.Window;
import com.zipinfo.data.juso.JusoClient;
import com.zipinfo.data.juso.TailRepair;
import com.zipinfo.data.version.Root;
import com.zipinfo.data.version.VersionInfo;
import com.zipinfo.data.version.VersionWindow;
import com.zipinfo.service.engine.Engine;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 켜질 때 지킴(7-1 설계 g판 4.7)의 읽기만 하는 쪽. {@code Main check}가 쓰고, 7-2가 켜기 앞 지킴(ExecStartPre)으로 건다.
 * 파일을 고치지 않는다(돌고 있는 일꾼이 덧붙이는 꼬리를 자르지 않게).
 * <ul>
 * <li>막힘(끝 코드 1): 얼린 것(설정·판 정의·카드 v2·틀)의 지문이나 꼴이 다름, 지금 판의 잠정 길이가 K05와 다름,
 *     가운데가 깨진 주소 파일, 모델 키 변수 없음</li>
 * <li>경고(끝 코드 0): 고칠 수 있는 주소 파일 꼬리(다음 serve가 켜질 때 고친다), 도로명주소 키 변수 없음, 판 없음(첫 make 전),
 *     지금 판을 읽지 못함. 뒤의 둘은 serve가 켜지고 판 없음으로 도는 것과 맞춘다. check는 판 파일의 해시를 대지 않는다
 *     (serve의 VersionStore.open이 댄다).</li>
 * </ul>
 * 글에는 키·주소·지역 코드를 넣지 않는다.
 */
public final class Checks {
    public static final String MODEL_KEY_ENV = "ANTHROPIC_API_KEY";

    /** info: 판 ID와 창 같은 알림 줄(빌드는 Main이 찍는다). */
    public record Report(List<String> problems, List<String> warnings, List<String> info) {
        public boolean ok() {
            return problems.isEmpty();
        }
    }

    private Checks() {}

    public static Report run(Path experiment, Path rootDir, Map<String, String> env) {
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> info = new ArrayList<>();
        Engine engine = null;
        try {
            engine = Engine.load(experiment);
            info.add("얼린 것: 설정·판 정의(c11)·카드 v2·틀 지문 같음, K05 잠정 " + engine.k05() + "달");
        } catch (IOException | RuntimeException e) {
            problems.add("얼린 것: " + e.getMessage());
        }
        if (blank(env.get(MODEL_KEY_ENV))) {
            problems.add("모델 키 변수(" + MODEL_KEY_ENV + ")가 없다");
        }
        if (blank(env.get(JusoClient.KEY_ENV))) {
            warnings.add("도로명주소 키 변수(" + JusoClient.KEY_ENV + ")가 없다. 쌓인 주소만 찾고 새 주소는 잠시 뒤 다시로 돌려보낸다");
        }
        Root root = new Root(rootDir);
        try {
            String t = TailRepair.inspect(root.road(), AddressBook.HEADER);
            if (t != null) {
                warnings.add(t);
            }
        } catch (IOException e) {
            problems.add("주소 쌓는 파일의 가운데가 깨졌다: " + e.getMessage());
        }
        try {
            String id = root.read(root.current());
            if (id == null) {
                warnings.add("판이 없다(첫 make 전). 일은 판 없음으로 돌려보내고 10분마다 다시 연다");
            } else {
                Window w = VersionWindow.of(VersionInfo.read(root.version(id).resolve(VersionInfo.NAME)));
                info.add("판 " + id + ", 창 " + w.first() + "~" + w.last() + ", 잠정 " + w.provMonths() + "달");
                String k = engine == null ? null : k05Problem(id, w, engine.k05());
                if (k != null) {
                    problems.add(k);
                }
            }
        } catch (IOException | RuntimeException e) {
            warnings.add("지금 판을 읽지 못했다(serve는 켜지고 판 없음으로 돌려보낸다): " + e.getMessage());
        }
        return new Report(List.copyOf(problems), List.copyOf(warnings), List.copyOf(info));
    }

    /**
     * 판의 잠정 길이가 K05와 다르면 그 글. 지금 ai-data의 판은 잠정 길이가 늘 3달(VersionWindow.PROV_MONTHS)이고 K05도 3달이라
     * 나지 않는다. 한쪽만 바뀌는 때를 막는 지킴이다.
     */
    static String k05Problem(String id, Window w, int k05) {
        return w.provMonths() == k05 ? null : "판 " + id + "의 잠정 길이(" + w.provMonths() + "달)가 카드 K05(" + k05 + "달)와 다르다";
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
