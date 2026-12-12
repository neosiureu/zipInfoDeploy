package com.zipinfo.service.engine;

import com.zipinfo.service.Prints;
import com.zipinfo.service.input.Questions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 켜질 때 대는 지문(7-1 설계 g판 4.7). 모두 줄 끝을 LF로 맞춘 SHA-256이다(하네스 Fingerprint와 같은 셈, 사용자 PC는 글 파일을 CRLF로 꺼낸다).
 * 값은 5-4 얼림 글(remeasure1_freeze_v1.md 3절의 설정·카드 열 장)과 저장소(576cda4)에서 옮겼다.
 * 하나라도 다르면 일꾼은 켜지지 않는다. 모델이 보는 글(시스템 글, 카드, 도구 설명의 창 밖 글, 모델 설정)을 5-4와 같게 묶는다.
 */
public final class Locks {
    public static final String VARIANT = "c11";
    public static final String SETTINGS_FILE = "harness/settings/remeasure1_v4.json";
    public static final String SETTINGS = "FB2381D7496DEE935E048BD61AA13E945E6E0179B1DF835CD6A44C6A57F03F02";
    public static final String VARIANTS_FILE = "variants/variants_v1.json";
    public static final String VARIANTS = "6A07BE972F66F7E068C55013DA28D8EF46FF372B4D02012F0D1BC167DB6124B3";
    /** 카드 v2 폴더(열 장, K01 3DC2AEF9… ~ K10 A8490939…)의 지문. */
    public static final String CARDS_DIR = "cards/v2";
    public static final String CARDS = "400077472EB0A675EEA864B8F3773CD6A602EFD4E7361462C84972E6DF8315D7";
    public static final String TEMPLATES_FILE = "questions/templates_v0.json";

    private Locks() {}

    /** 다른 지문의 글(값은 넣지 않는다). 비면 모두 같다. */
    public static List<String> check(Path experiment) {
        List<String> out = new ArrayList<>();
        one(out, "설정 파일", experiment.resolve(SETTINGS_FILE), SETTINGS, false);
        one(out, "판 정의 파일", experiment.resolve(VARIANTS_FILE), VARIANTS, false);
        one(out, "카드 v2 폴더", experiment.resolve(CARDS_DIR), CARDS, true);
        one(out, "틀 파일", experiment.resolve(TEMPLATES_FILE), Questions.SHA256, false);
        return out;
    }

    private static void one(List<String> out, String what, Path p, String want, boolean folder) {
        try {
            if (folder ? !Files.isDirectory(p) : !Files.isRegularFile(p)) {
                out.add(what + "이 없다");
                return;
            }
            if (!(folder ? Prints.folder(p) : Prints.file(p)).equals(want)) {
                out.add(what + "의 지문이 다르다");
            }
        } catch (IOException e) {
            out.add(what + "을 읽지 못했다");
        }
    }
}
