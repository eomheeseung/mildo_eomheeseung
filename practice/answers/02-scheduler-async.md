# 02. 스케줄러와 비동기 — 답지

문제: [`../problems/02-scheduler-async.md`](../problems/02-scheduler-async.md) · 근거: [함정 C-7·C-8](../../docs/ops/pitfalls.md), [결정 §39](../../docs/design/engineering-decisions.md)

이름·문법은 달라도 됩니다. **「빠지면 틀린 것」** 이 다 지켜졌는지로 채점합니다.

---

## 단원 7. `@Scheduled` 실행기

### 1단계

```java
"taskScheduler"            // ①
ThreadPoolTaskScheduler    // ②
setPoolSize                // ③
"sched-"                   // ④
```

### 2단계

```java
@Configuration
public class SchedulingConfig {

    static final int POOL_SIZE = 8;

    @Bean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(POOL_SIZE);
        scheduler.setThreadNamePrefix("sched-");
        return scheduler;
    }
}
```

**빠지면 틀린 것**
1. 빈 이름 **`taskScheduler`** — `TaskScheduler` 빈이 여럿이라 「하나뿐」 규칙이 안 통하고, 이름 규칙(2단계)으로 골라지게 해야 한다. 다른 이름이면 다시 스레드 하나(`pool-N-thread-1`)로 떨어진다.
2. **`ThreadPoolTaskScheduler`** + 풀 크기 2 이상. `SimpleAsyncTaskScheduler` 는 틀림 — fixedDelay 작업이 스케줄러 스레드 하나에서 돈다.

### 3단계

```java
@SpringJUnitConfig(SchedulingConfigTest.Ctx.class)
class SchedulingConfigTest {

    @Configuration
    @EnableScheduling
    @Import(SchedulingConfig.class)
    static class Ctx {
        // 운영의 웹소켓 하트비트 스케줄러 흉내 — 이게 있어야 실제 상황(빈 여럿)이 재현된다
        @Bean ThreadPoolTaskScheduler webSocketHeartbeatScheduler() { return new ThreadPoolTaskScheduler(); }
        @Bean ThreadPoolTaskScheduler messageBrokerTaskScheduler() { return new ThreadPoolTaskScheduler(); }
        @Bean Jobs jobs() { return new Jobs(); }
    }

    static class Jobs {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger fastRuns = new AtomicInteger();
        volatile String fastThread;

        @Scheduled(fixedDelay = 50)
        void slow() throws InterruptedException {
            release.await();                       // 붙잡아 둔다
        }

        @Scheduled(fixedDelay = 20)
        void fast() {
            fastRuns.incrementAndGet();
            fastThread = Thread.currentThread().getName();
        }
    }

    @Autowired Jobs jobs;

    @AfterEach
    void releaseSlow() { jobs.release.countDown(); }

    @Test
    void slowJobDoesNotBlockOthers() throws Exception {
        Thread.sleep(200);                          // slow 가 잡힐 시간
        int before = jobs.fastRuns.get();
        Thread.sleep(500);
        assertThat(jobs.fastRuns.get()).isGreaterThanOrEqualTo(before + 5);
    }

    @Test
    void jobsRunOnConfiguredScheduler() throws Exception {
        Thread.sleep(200);
        assertThat(jobs.fastThread).startsWith("sched-");
    }
}
```

**빠지면 틀린 것**
1. 테스트 컨텍스트에 **하트비트 흉내 스케줄러 빈** — 없으면 빈이 하나라 수정 전에도 통과해 버린다(재현이 안 됨).
2. `slow` 를 **붙잡은 상태에서** `fast` 횟수가 **늘어나는지** 단언(전/후 비교).
3. 스레드 이름 `sched-` 단언(하트비트 스케줄러를 빌려 쓰지 않음).
4. 끝나면 래치를 풀어 준다.

---

## 단원 8. `@Async` 실행기와 가상 스레드

### 1단계

```java
"taskExecutor"           // ①
"async-"                 // ②
setVirtualThreads        // ③
```

### 2단계

```java
@Component
public class AiCallLimiter {

    private final Semaphore permits = new Semaphore(20, true);   // 동시 20, 공정 모드

    public <T> T run(Supplier<T> call) {
        boolean acquired;
        try {
            acquired = permits.tryAcquire(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiBusyException("대기 중 인터럽트");
        }
        if (!acquired) {
            throw new AiBusyException("AI 자리 대기 초과");      // 재시도 안 함
        }
        try {
            return call.get();
        } finally {
            permits.release();                                  // 얻은 경우에만 여기 온다
        }
    }
}
```

**빠지면 틀린 것**
1. **`tryAcquire(60, SECONDS)`** — 무한 대기 `acquire()` 는 몰릴 때 줄이 끝없이 길어진다.
2. **얻었을 때만, `finally` 에서** `release()` — 못 얻었는데 놓으면 허가 수가 늘고, 예외로 끝날 때 안 놓으면 자리가 샌다(언젠가 모두 60초씩 기다리다 실패).
3. **공정 모드** `new Semaphore(20, true)` — 새치기가 되면 「최대 60초」 약속이 깨진다.
4. 인터럽트를 받으면 **인터럽트 상태를 되살린다.**
- 덧붙이면 좋은 것(결정 §39): 자리는 **실제 요청 한 번** 단위로 쥔다(재시도 사이 쉬는 동안 쥐지 않음). 대기 초과로 포기한 요청은 재시도하지 않는다(줄이 길다는 신호에 다시 서면 줄이 더 길어짐). 예외 메시지에 「timeout」 같은 단어를 쓰지 않는다 — 기존 재시도 판정이 메시지 문자열을 봐서 재시도돼 버린다.

### 3단계

```java
@Configuration
@EnableAsync
public class AsyncConfig {
    @Bean(name = "taskExecutor")                       // 이 이름이어야 실행기가 여럿일 때도 골라진다
    public SimpleAsyncTaskExecutor taskExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("async-");
        executor.setVirtualThreads(true);
        return executor;
    }
}

@Component @RequiredArgsConstructor
public class ReportJob {
    private final AiCallLimiter limiter;
    private final AiClient aiClient;
    private final ReportWriter reportWriter;

    @Async                                             // 가상 스레드, 트랜잭션 없음
    public void generate(Long userId) {
        String text;
        try {
            text = limiter.run(() -> aiClient.createReport(userId));   // 동시 20, 트랜잭션 밖
        } catch (AiBusyException e) {
            reportWriter.markFailed(userId);
            return;
        }
        reportWriter.save(userId, text);               // 다른 빈 → 프록시 → 짧은 트랜잭션
    }
}

@Component @RequiredArgsConstructor
public class ReportWriter {
    private final ReportRepository reportRepository;

    @Transactional
    public void save(Long userId, String text) { reportRepository.save(Report.of(userId, text)); }

    @Transactional
    public void markFailed(Long userId) { ... }
}
```

**빠지면 틀린 것**
1. 실행기 빈 이름 **`taskExecutor`** + `setVirtualThreads(true)` — 이름이 다르면 실행기가 여럿일 때 기본 실행기(호출마다 **플랫폼** 스레드)로 떨어진다.
2. AI 호출이 **`@Transactional` 밖**, 세마포어를 거침.
3. 저장은 **다른 빈의 `@Transactional`** — 같은 클래스에서 부르면 자기 호출이라 프록시를 안 거쳐 트랜잭션이 안 걸린다(`@Async` 도 같은 이유로 다른 빈에서 불러야 함 — 함정 C-1).
- 덧붙이면 좋은 것: 가상 스레드는 개수 제한이 없으니 진짜 한계는 **DB 커넥션 풀** — 트랜잭션을 저장 몇 ms 로만 잡아 커넥션을 오래 쥐지 않는다. 이 경로에 `synchronized` 안 대기가 있으면 pinning(Java 21) — `ReentrantLock` 으로.
