import { useEffect, useRef, useState } from "react";
import { axiosAPI } from "../../api/axiosApi";
import "../../css/stock/AiPriceCompare.css";

/*
 * 매물 상세의 AI 시세 비교(8번 설계 b판).
 * - 질문은 자유 글이 아니라 잰 유형 버튼으로만 고른다(월세 T1·T2·T3·T4, 매매·전세 T1·T2·T3·T5). T3만 달 수(1·3·6)를 고른다.
 * - 백엔드: POST /api/ai/price-compare 로 받기, GET /api/ai/price-compare/{일 ID} 로 묻기(axiosAPI의 baseURL 앞 /api는 vercel·vite가 뗀다).
 * - 상태는 이 컴포넌트에만 둔다. 매물 상세(StockItemDetail)는 부모가 그릴 때마다 다시 만들어지므로 그 안에 두지 않는다.
 *   부모가 key={stockNo}로 그리므로 매물을 바꾸면 새로 시작하고, 묻기도 멈춘다.
 * - VITE_AI_COMPARE=on 일 때만 그린다(서버에서 켜기 전에 프런트가 먼저 배포돼도 보이지 않게).
 */

const ENABLED = import.meta.env.VITE_AI_COMPARE === "on";

const QUESTIONS = {
  T1: "주변 실거래가와 비교",
  T2: "같은 단지 거래와 비교",
  T3: "최근 거래와 비교",
  T4: "보증금·월세 합쳐 비교",
  T5: "단지 1년 거래량과 함께",
};
// 거래 갈래(stockType: 0 매매, 1 전세, 2 월세)마다 여는 유형. 일꾼의 Questions와 같다.
const TYPES_OF_DEAL = {
  0: ["T1", "T2", "T3", "T5"],
  1: ["T1", "T2", "T3", "T5"],
  2: ["T1", "T2", "T3", "T4"],
};
const MONTHS = [1, 3, 6];
const POLL_MS = 3000;
const GIVE_UP_MS = 240000; // 일꾼의 한 실행 3분에 기다림을 더한 것
const RETRY_KINDS = new Set(["RETRY_LATER", "BUSY", "NO_ANSWER"]);
const RETRY_TEXT = "잠시 뒤 다시 해 주세요.";

function basisText(basis) {
  if (!basis) return "";
  const parts = [];
  const w = basis.windowEnd;
  if (typeof w === "string" && /^\d{6}$/.test(w)) {
    parts.push(`${w.slice(0, 4)}년 ${Number(w.slice(4))}월 계약분까지`); // windowEnd는 계약 월 창의 끝 달이다(신고 달이 아니다)
  }
  if (typeof basis.madeOn === "string" && /^\d{4}-\d{2}-\d{2}$/.test(basis.madeOn)) {
    parts.push(`자료 ${basis.madeOn} 기준`);
  }
  return parts.join(" · ");
}

function askedLabel(asked) {
  if (!asked) return "";
  if (asked.type === "T3") return `최근 ${asked.months}달 거래와 비교`;
  return QUESTIONS[asked.type] ?? "";
}

export default function AiPriceCompare({ stockNo, stockType, sellYn, loggedIn, onLogin }) {
  const [months, setMonths] = useState(3);
  const [asked, setAsked] = useState(null); // { type, months }
  const [phase, setPhase] = useState("idle"); // idle | waiting | done | notice
  const [answer, setAnswer] = useState(null); // { text, basis }
  const [notice, setNotice] = useState(null); // { text, retry, login }
  const [elapsed, setElapsed] = useState(0);
  const alive = useRef(true);
  const timer = useRef(null);
  const tick = useRef(null);
  const started = useRef(0);

  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
      clearTimeout(timer.current);
      clearInterval(tick.current);
    };
  }, []);

  const stop = () => {
    clearTimeout(timer.current);
    clearInterval(tick.current);
  };

  const showNotice = (text, extra = {}) => {
    stop();
    setNotice({ text: text || RETRY_TEXT, ...extra });
    setPhase("notice");
  };

  const fromError = (e) => {
    const s = e?.response?.status;
    if (s === 401) return showNotice("로그인이 필요해요. 다시 로그인해 주세요.", { login: true });
    if (s === 404) return showNotice("이 매물을 찾지 못했어요.");
    if (s === 400) return showNotice("요청을 처리하지 못했어요.");
    return showNotice(RETRY_TEXT, { retry: true });
  };

  const fromView = (d, job) => {
    if (!d || typeof d !== "object") return showNotice(RETRY_TEXT, { retry: true });
    if (d.status === "queued" || d.status === "running") return poll(job, POLL_MS);
    if (d.status === "done" && typeof d.answer === "string") {
      stop();
      setAnswer({ text: d.answer, basis: d.basis });
      setPhase("done");
      return;
    }
    if (d.status === "failed" || d.status === "refused") {
      return showNotice(d.message, { retry: RETRY_KINDS.has(d.kind) });
    }
    return showNotice(RETRY_TEXT, { retry: true });
  };

  const poll = (job, delay) => {
    clearTimeout(timer.current);
    timer.current = setTimeout(async () => {
      if (!alive.current) return;
      if (Date.now() - started.current > GIVE_UP_MS) return showNotice(RETRY_TEXT, { retry: true });
      try {
        const res = await axiosAPI.get(`/api/ai/price-compare/${encodeURIComponent(job)}`);
        if (alive.current) fromView(res.data, job);
      } catch (e) {
        if (alive.current) fromError(e);
      }
    }, delay);
  };

  const ask = async (type) => {
    if (phase === "waiting") return;
    const m = type === "T3" ? months : null;
    stop();
    setAsked({ type, months: m });
    setAnswer(null);
    setNotice(null);
    setPhase("waiting");
    started.current = Date.now();
    setElapsed(0);
    tick.current = setInterval(() => {
      if (alive.current) setElapsed(Math.floor((Date.now() - started.current) / 1000));
    }, 1000);
    try {
      const res = await axiosAPI.post("/api/ai/price-compare", { stockNo, type, months: m });
      if (!alive.current) return;
      const d = res.data;
      if (d?.status === "refused") return showNotice(d.message, { retry: RETRY_KINDS.has(d.kind) });
      if (typeof d?.job === "string") return poll(d.job, d.status === "done" ? 0 : POLL_MS);
      return showNotice(RETRY_TEXT, { retry: true });
    } catch (e) {
      if (alive.current) fromError(e);
    }
  };

  if (!ENABLED) return null;
  const types = TYPES_OF_DEAL[stockType];
  if (!types) return null;
  const waiting = phase === "waiting";

  return (
    <section className="ai-compare" aria-label="AI 시세 비교">
      <div className="ai-compare-head">
        <span className="ai-compare-title">AI 시세 비교</span>
        <span className="ai-compare-sub">국토교통부 실거래가 기준</span>
      </div>

      {sellYn === "Y" ? (
        <p className="ai-compare-note">계약이 끝난 매물은 AI 비교를 하지 않아요.</p>
      ) : !loggedIn ? (
        <div className="ai-compare-login">
          <p className="ai-compare-note">로그인하면 이 매물 값을 주변 실거래가와 견줘 볼 수 있어요.</p>
          <button type="button" className="ai-compare-link" onClick={onLogin}>
            로그인
          </button>
        </div>
      ) : (
        <>
          <div className="ai-compare-buttons">
            {types.map((t) => (
              <button
                key={t}
                type="button"
                className={`ai-compare-btn ${asked?.type === t ? "active" : ""}`}
                disabled={waiting}
                onClick={() => ask(t)}
              >
                {t === "T3" ? `최근 ${months}달 거래와 비교` : QUESTIONS[t]}
              </button>
            ))}
          </div>
          {types.includes("T3") && (
            <div className="ai-compare-months" role="group" aria-label="최근 거래 기간">
              <span className="ai-compare-months-label">최근 거래 기간</span>
              {MONTHS.map((m) => (
                <button
                  key={m}
                  type="button"
                  className={`ai-compare-chip ${months === m ? "on" : ""}`}
                  aria-pressed={months === m}
                  disabled={waiting}
                  onClick={() => setMonths(m)}
                >
                  {m}달
                </button>
              ))}
            </div>
          )}

          {waiting && (
            <div className="ai-compare-wait" role="status">
              <span className="ai-compare-spinner" aria-hidden="true" />
              AI가 실거래 자료를 보고 있어요 · {elapsed}초 (보통 20~30초)
            </div>
          )}

          {phase === "done" && answer && (
            <div className="ai-compare-answer">
              <div className="ai-compare-q">{askedLabel(asked)}</div>
              <p className="ai-compare-text">{answer.text}</p>
              {basisText(answer.basis) && <div className="ai-compare-basis">{basisText(answer.basis)}</div>}
              <div className="ai-compare-caution">
                AI가 공공 실거래 자료로 만든 참고 정보예요. 최근 달은 신고가 다 들어오지 않았을 수 있고, 실제 시세와 다를 수 있어요.
              </div>
            </div>
          )}

          {phase === "notice" && notice && (
            <div className="ai-compare-notice" role="alert">
              <span>{notice.text}</span>
              {notice.retry && asked && (
                <button type="button" className="ai-compare-link" onClick={() => ask(asked.type)}>
                  다시 해 보기
                </button>
              )}
              {notice.login && (
                <button type="button" className="ai-compare-link" onClick={onLogin}>
                  로그인
                </button>
              )}
            </div>
          )}
        </>
      )}
    </section>
  );
}
