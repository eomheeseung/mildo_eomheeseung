package mildo.ai.client;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * AI 공급사로 동시에 나가는 호출 수 제한(벌크헤드). → 결정 §39
 *
 * <p><b>왜.</b> 가상 스레드를 켠 뒤 요청 처리·{@code @Async} 에 스레드 풀이 없어, 풀이 하던 「동시에 N개만」이 사라졌다.
 * 가입·리포트가 몰리면 AI 호출이 한꺼번에 수백 개 나가 공급사 한도(429)·응답 시간·비용을 터뜨릴 수 있다.
 * 가상 스레드는 풀로 제한하지 않고(JEP 444), 보호할 자원 앞에 세마포어를 둔다.</p>
 *
 * <ul>
 *   <li>공급사별 세마포어(공정 모드 — 먼저 기다린 순서). 기본 Claude 20 · OpenAI 10. 운영 30일 최고 동시 호출은 Claude 5.</li>
 *   <li>자리는 <b>실제 요청 한 번</b>마다 잡고 돌려준다. 재시도 사이 쉬는 동안은 쥐지 않는다(호출부 재시도 루프가 매번 다시 부른다).</li>
 *   <li>최대 대기(기본 60초)를 넘기면 {@link AiConcurrencyLimitException} — 재시도하지 않고 기존 AI 실패(503)로 끝난다.</li>
 *   <li>한도 0 = 제한 끔(배포 없이 되돌리기). 서버 한 대 전제(메모리 안 세마포어).</li>
 * </ul>
 *
 * <p>제외: 오류 알림 메일에 붙이는 AI 설명 — 장애 때 막히면 안 된다.</p>
 */
@Slf4j
@Component
public class AiConcurrencyLimiter {

    public enum Provider { CLAUDE, OPENAI }

    /** 이보다 오래 기다렸으면 로그를 남긴다 — 한도가 작은지 보는 근거. */
    private static final long SLOW_WAIT_LOG_MS = 1000;

    private final Map<Provider, Semaphore> semaphores = new EnumMap<>(Provider.class);
    private final Map<Provider, Integer> limits = new EnumMap<>(Provider.class);
    private final Duration maxWait;

    @Autowired
    public AiConcurrencyLimiter(@Value("${app.ai.concurrency.claude:20}") int claude,
                                @Value("${app.ai.concurrency.openai:10}") int openai,
                                @Value("${app.ai.concurrency.max-wait-seconds:60}") long maxWaitSeconds) {
        this(claude, openai, Duration.ofSeconds(maxWaitSeconds));
    }

    /** 테스트용 — 대기 시간을 밀리초 단위로 줄여 돌린다. */
    AiConcurrencyLimiter(int claude, int openai, Duration maxWait) {
        this.maxWait = maxWait;
        put(Provider.CLAUDE, claude);
        put(Provider.OPENAI, openai);
        log.info("[AI_LIMIT] 동시 호출 한도 claude={} openai={} maxWait={}s (0 = 제한 없음)",
                claude, openai, maxWait.toSeconds());
    }

    private void put(Provider p, int limit) {
        limits.put(p, Math.max(limit, 0));
        if (limit > 0) {
            semaphores.put(p, new Semaphore(limit, true)); // fair — 새치기가 되면 「최대 60초 대기」가 깨진다
        }
    }

    /** 자리를 받아 {@code call} 을 한 번 실행하고, 성공·실패와 상관없이 자리를 돌려준다. */
    public <T> T run(Provider provider, Supplier<T> call) {
        Semaphore s = semaphores.get(provider);
        if (s == null) {
            return call.get();
        }
        long started = System.nanoTime();
        boolean acquired;
        try {
            acquired = s.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiConcurrencyLimitException(provider, "interrupted");
        }
        long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (!acquired) {
            // 메시지에 「timeout」 류 단어를 쓰지 않는다 — 재시도 판정이 메시지 문자열도 보기 때문(재시도되면 붐빌 때 더 붐빈다)
            log.warn("[AI_LIMIT] 자리 못 받음 provider={} limit={} waitedMs={}", provider, limits.get(provider), waitedMs);
            throw new AiConcurrencyLimitException(provider, limits.get(provider), waitedMs);
        }
        try {
            if (waitedMs >= SLOW_WAIT_LOG_MS) {
                log.info("[AI_LIMIT] 대기 provider={} waitedMs={} inUse={}/{}",
                        provider, waitedMs, inUse(provider), limits.get(provider));
            }
            return call.get();
        } finally {
            s.release(); // 예외로 끝나도 반납 — 자리가 새면 언젠가 모든 요청이 60초씩 기다리다 실패한다
        }
    }

    /** 지금 쓰고 있는 자리 수. 제한이 꺼져 있으면 0. */
    public int inUse(Provider provider) {
        Semaphore s = semaphores.get(provider);
        return s == null ? 0 : limits.get(provider) - s.availablePermits();
    }
}

/**
 * Claude 요청 한 번마다 자리를 받는 감싸개(데코레이터). 설정 클래스가 이것을 빈으로 등록하므로,
 * 이 빈을 쓰는 서비스는 코드 변경 없이 제한 안으로 들어온다.
 */
class LimitedAnthropicApi implements AnthropicApi {

    private final AnthropicApi delegate;
    private final AiConcurrencyLimiter limiter;

    LimitedAnthropicApi(AnthropicApi delegate, AiConcurrencyLimiter limiter) {
        this.delegate = delegate;
        this.limiter = limiter;
    }

    @Override
    public JsonNode createMessage(Map<String, Object> body) {
        return limiter.run(AiConcurrencyLimiter.Provider.CLAUDE, () -> delegate.createMessage(body));
    }
}

/* ───────────── 함께 고친 재시도 판정 (AiRetryUtils 발췌) ─────────────

    /**
     * 재시도할 네트워크 오류(연결 거부·연결 시간 초과·끊김 등)인지 판별.
     * 응답 대기 시간 초과는 제외 — 연결은 됐는데 응답이 타임아웃(Claude 180초)까지 안 온 것이라,
     * 다시 보내면 같은 시간을 또 기다린다. 예전에는 3번 더 보내 최악 약 12분 매달렸다.
     *\/
    public static boolean isNetworkError(Throwable e) {
        if (e == null) return false;
        if (isResponseTimeout(e)) return false;
        ... (기존: 원인 사슬에서 연결 끊김·거부 등을 찾는다)
    }

    /**
     * 연결은 됐는데 응답을 기다리다 시간이 다 됐는가. 원인 사슬에 연결 단계 실패가 하나라도 있으면 false(재시도 대상).
     * JDK HttpClient 는 HttpTimeoutException(연결은 그 하위 HttpConnectTimeoutException — 그래서 연결 쪽을 먼저 본다),
     * OkHttp(OpenAI SDK)는 SocketTimeoutException·InterruptedIOException("timeout") 을 던진다.
     *\/
    static boolean isResponseTimeout(Throwable e) {
        boolean timeout = false;
        for (Throwable c = e; c != null; c = c.getCause()) {
            String lower = c.getMessage() == null ? "" : c.getMessage().toLowerCase();
            if (c instanceof java.net.http.HttpConnectTimeoutException
                    || c instanceof java.net.ConnectException
                    || lower.contains("connect timed out")) {
                return false;
            }
            if (c instanceof java.net.http.HttpTimeoutException
                    || c instanceof java.net.SocketTimeoutException
                    || (c instanceof java.io.InterruptedIOException && lower.contains("timeout"))
                    || lower.contains("read timed out")
                    || lower.contains("request timed out")) {
                timeout = true;
            }
        }
        return timeout;
    }
*/
