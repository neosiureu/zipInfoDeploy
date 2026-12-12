package com.zipinfo.service.engine;

import com.zipinfo.ai.cards.Cards;
import com.zipinfo.ai.reflex.Memory;
import com.zipinfo.ai.reflex.Part;
import com.zipinfo.ai.reflex.Setup;
import com.zipinfo.ai.reflex.Variant;
import com.zipinfo.ai.reflex.Variants;
import com.zipinfo.ai.tools.DataSet;
import com.zipinfo.service.Prints;
import com.zipinfo.service.input.Questions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 켜질 때 한 번 읽는 얼린 것(7-1 설계 g판 4.5): 설정(모델·캐시·턴 상한·단가표), 판 c11, 카드 v2, 틀. 모두 저장소 사본의 experiment에서 읽는다.
 * <ul>
 * <li>먼저 지문을 댄다({@link Locks}). 다르면 IOException이고 일꾼은 켜지지 않는다.</li>
 * <li>한 실행의 Setup은 하네스 {@code Runner}와 같은 길이다: {@code Setup.of(c11, 판 자료, 카드, 목록, 기억, 턴 상한)}.
 *     c11에는 ⓪·⑤가 없어 목록과 기억을 읽지 않는다(null, Memory.EMPTY). 든 판이면 켜지지 않는다.</li>
 * <li>K05의 잠정 길이를 읽어 둔다. 판의 잠정 길이와 대는 것은 판을 열 때다({@link Versions}).</li>
 * </ul>
 */
public final class Engine {
    private final Settings settings;
    private final Variant variant;
    private final Cards cards;
    private final Questions questions;
    private final int k05;

    private Engine(Settings settings, Variant variant, Cards cards, Questions questions, int k05) {
        this.settings = settings;
        this.variant = variant;
        this.cards = cards;
        this.questions = questions;
        this.k05 = k05;
    }

    public static Engine load(Path experiment) throws IOException {
        List<String> bad = Locks.check(experiment);
        if (!bad.isEmpty()) {
            throw new IOException(String.join(", ", bad));
        }
        Variant v = Variants.load(experiment.resolve(Locks.VARIANTS_FILE)).stream().filter(x -> x.id().equals(Locks.VARIANT)).findFirst()
                .orElseThrow(() -> new IOException("판 정의에 c11이 없다"));
        if (v.parts().contains(Part.INTENT) || v.parts().contains(Part.MEMORY)) {
            throw new IOException("일꾼은 ⓪·⑤가 든 판을 돌리지 않는다");
        }
        Settings s = Settings.parse(Prints.lf(Files.readAllBytes(experiment.resolve(Locks.SETTINGS_FILE))), v.model());
        Cards cards = Cards.load(experiment.resolve(Locks.CARDS_DIR));
        Questions q = Questions.load(experiment.resolve(Locks.TEMPLATES_FILE));
        int k05 = K05.months(cards);
        if (k05 == 0) {
            throw new IOException("카드 K05의 잠정 길이를 읽지 못했다");
        }
        return new Engine(s, v, cards, q, k05);
    }

    public Setup setup(DataSet data) {
        return Setup.of(variant, data, cards, null, Memory.EMPTY, settings.maxTurns());
    }

    public Settings settings() {
        return settings;
    }

    public Variant variant() {
        return variant;
    }

    public Cards cards() {
        return cards;
    }

    public Questions questions() {
        return questions;
    }

    /** 카드 K05가 말하는 잠정 길이(달). */
    public int k05() {
        return k05;
    }
}
