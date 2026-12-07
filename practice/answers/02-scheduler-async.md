# 02. 스케줄러와 비동기 — 답지

문제: [`../problems/02-scheduler-async.md`](../problems/02-scheduler-async.md) · 근거: [함정 C-7·C-8](../../docs/ops/pitfalls.md), [결정 §39](../../docs/design/engineering-decisions.md)

---

## 단원 7. `@Scheduled` 실행기

**7-1.** 예약 작업 전부가 **스레드 하나**(Spring 이 마지막에 만드는 단일 스레드 실행기)에서 돌고 있었다는 뜻. 한 작업이 오래 걸리면 나머지 작업이 **전부 그 뒤에 줄을 서서** 늦게 시작한다(홈 후보 교체가 다른 배치에 밀릴 수 있음).

**7-2.**
1. 컨텍스트에 `TaskScheduler` 빈이 **딱 하나**면 그것
2. 여럿이면 **이름이 `taskScheduler`** 인 빈
3. 없으면 **스레드 하나짜리 로컬 실행기**(`pool-N-thread-1`)

**7-3.**
- 물러나는 조건: 컨텍스트에 `TaskScheduler`·`ScheduledExecutorService` 빈이 **이름과 상관없이 하나라도** 있으면(타입으로 검사). 밀도는 웹소켓 하트비트용 스케줄러 빈들 때문에 물러나 7-2 의 3단계로 떨어졌다.
- 물러나지 않아도 한 줄: 가상 스레드 **켬** → `SimpleAsyncTaskScheduler` 인데 fixedDelay 작업은 **스케줄러 스레드 하나**에서 직접 돈다. **끔** → `ThreadPoolTaskScheduler` **풀 크기 1**.
- 꼭 들어갈 말: 「기본값부터 한 줄」 — 하트비트 빈은 원인이 아니라 경로만 바꿨다.
- 덧붙이면 좋은 것: 물러난 뒤엔 `spring.task.scheduling.pool.size` 설정도 안 먹는다.

**7-4.** 오버라이드가 아니다. Boot 는 물러나 그 자리에 빈이 **없고**, Framework 의 선택 2단계(「`taskScheduler` 라는 이름의 빈」)라는 **빈 자리를 채운** 것이다. 같은 이름 빈을 두 번 등록하는 건 기본적으로 금지(`allow-bean-definition-overriding=false`). 다른 이름이면 빈이 여럿이라 1·2단계 모두 실패 → **다시 한 줄**로 떨어진다.

**7-5.** **동시에 최대 8개 작업이 돈다.** 스레드는 필요할 때 8개까지 만들어 재사용한다. 9번째 작업은 **대기열에서 기다렸다가**(사라지지 않음) 빈 스레드가 나면 돈다. **같은 작업은 자기 자신과 겹치지 않는다**(한 번 끝나야 다음 실행을 예약).

**7-6.**
1. 예약 작업은 **개수가 정해져 있다**(약 25개) — 요청 수에 비례해 늘지 않으므로 가상 스레드의 장점(수만 개를 싸게)이 필요 없다.
2. 풀 크기가 **칸막이(상한)** — 배치가 동시에 DB 커넥션을 최대 8개만 쥔다(운영 풀 35).
3. 고정된 스레드 이름(`sched-N`)으로 로그에서 알아보기 쉽다. 덧붙여 가상 스레드에선 `synchronized` 안의 대기가 pinning 위험.

**7-7.** (셋 이상)
- 같은 테이블을 만지는 작업이 이제 **동시에** 돈다 — 겹치는 시각의 작업 쌍이 같은 행을 고치나
- **DB 커넥션** — 동시 8개가 커넥션을 쥐어도 요청 몫이 남나
- **ThreadLocal** 이 풀 스레드에 남아 다음 작업으로 새나
- 예외가 나도 다른 작업·다음 회차가 계속 도나
- 종료 시 돌던 작업이 끊기면(인터럽트·롤백) 다시 돌려도 안전한가(멱등)
- 서버가 N대면 같은 작업이 서버마다 돈다(별도 문제)

### 2단계

```java
@Bean(name = "taskScheduler")                              // ①
public ThreadPoolTaskScheduler taskScheduler() {           // ②
    ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(POOL_SIZE);                      // ③
    scheduler.setThreadNamePrefix("sched-");               // ④
    return scheduler;
}
```

- `SimpleAsyncTaskScheduler` 를 쓰면 틀림 — fixedDelay 작업이 여전히 스레드 하나에서 돈다(실제로 이걸로 먼저 고쳤다가 테스트가 실패했다).

### 3단계 — 빠지면 틀린 것

1. 빈 이름이 **`taskScheduler`**(하트비트 빈이 있어 「하나뿐」 규칙이 안 통하므로).
2. 풀 크기 2 이상의 `ThreadPoolTaskScheduler`.
3. 테스트 시나리오:
   - 작업 둘 — `slow`(fixedDelay 짧게, 안에서 래치로 **붙잡아 둠**), `fast`(fixedDelay 짧게, 실행 횟수를 셈·스레드 이름 기록)
   - 하트비트 흉내로 `ThreadPoolTaskScheduler` 빈 둘을 같이 등록(실제 상황 재현)
   - `slow` 가 붙잡혀 있는 동안 `fast` 실행 횟수가 **계속 늘어나는지** 단언(예: 일정 시간 안에 5번 이상)
   - `fast` 가 도는 스레드 이름이 **`sched-` 로 시작**하는지 단언(하트비트 스케줄러를 빌려 쓰지 않음)
   - 끝나면 래치를 풀어 `slow` 를 놓아준다

---

## 단원 8. `@Async` 실행기와 가상 스레드

**8-1.**
1. `TaskExecutor` 빈이 **딱 하나**면 그것
2. 여럿이면 **이름이 `taskExecutor`** 인 빈
3. 없으면 `SimpleAsyncTaskExecutor` — **호출마다 새 스레드를 만든다**(재사용·상한 없음)

**8-2.** Boot 의 기본 실행기(가상 스레드 설정이 적용되는 `applicationTaskExecutor`)는 **`Executor` 빈이 이미 있으면 물러난다.** 밀도엔 하트비트 스케줄러(스케줄러도 `TaskExecutor` 다)와 별도 실행기 빈이 있어 물러났고, `TaskExecutor` 가 여럿이라 1·2단계도 실패 → 3단계 **기본 `SimpleAsyncTaskExecutor`(플랫폼 스레드)** 로 떨어졌다. 가상 스레드 설정은 그 경로에 적용되지 않는다.
- 꼭 들어갈 말: 「Boot 기본 실행기가 물러났다」, 「스케줄러도 TaskExecutor」

**8-3.** 예약 작업은 **개수가 고정**(약 25개)이라 작은 플랫폼 풀이 상한 역할까지 한다. `@Async` 작업은 **요청 수에 비례**해 늘고 대부분 AI·푸시 응답을 **기다리는 I/O** 라, 기다리는 동안 스택을 힙에 내려놓는 가상 스레드가 싸다. 플랫폼 스레드는 하나가 OS 스레드 하나(스택 예약 약 1MB)라 요청 비례로 만들면 위험하다.

**8-4.** 가상 스레드가 `synchronized` 블록 안에서 기다리면(Java 21) 자기를 태운 **운반 스레드(플랫폼)를 붙잡아** 그동안 다른 가상 스레드가 그 운반 스레드를 못 쓰는 현상. 원인은 `synchronized` 안의 I/O·대기. 홈 후보 묶음은 수십 초 DB 적재를 잠금 안에서 하므로 `synchronized` 대신 **`ReentrantLock`** 을 썼다. `@Async` 경로의 `synchronized` 5곳은 한 번만 하는 적재·메모리만 다루는 것이라 안전함을 확인했다.

**8-5.** 스레드가 아니라 **DB 커넥션 풀(운영 35, 대기 10초)** 이 먼저 닿는다. 요청도 같은 풀을 쓰므로 요청이 커넥션을 못 받는 게 위험. 대책: AI 앞 **세마포어(20)**, 커넥션 풀 자체가 칸막이, **트랜잭션을 짧게**(외부 호출은 밖) 해서 커넥션을 오래 안 쥠.

**8-6.** **적용되지 않는다.** 스케줄러 스레드는 일을 넘기고 바로 반환하므로, 그 뒤 비동기 작업의 양은 8 로 묶이지 않는다(예: 밀도톡 AI 틱 → 비동기 발화). 그 상한은 세마포어와 커넥션 풀이 맡는다.

**8-7.** 아니다. **AI 공급사**를 지킨다. 가상 스레드를 켜며 스레드 풀이 사라졌고, 풀이 덤으로 하던 **동시 실행 상한**도 같이 사라졌다. 몰리면 그 수만큼 공급사로 동시에 나가 조직 한도(429·과부하)와 비용이 튄다. DB 는 커넥션 풀이 이미 자기 상한이고, AI 호출은 트랜잭션 밖이라 두 상한이 얽히지 않는다. 원칙: **귀한 자원마다 그 입구에 자기 상한.**

### 2단계

```java
@Bean(name = "taskExecutor")                                   // ①
public SimpleAsyncTaskExecutor taskExecutor() {
    SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("async-");   // ②
    executor.setVirtualThreads(true);                          // ③
    return executor;
}
```

- 이름이 `taskExecutor` 가 아니면 틀림 — 실행기가 여럿이라 다시 기본(플랫폼)으로 떨어진다.

### 3단계 — 빠지면 틀린 것

```java
private final Semaphore claudePermits = new Semaphore(20, true);   // 공정 모드: 먼저 기다린 요청이 먼저

@Async   // taskExecutor = 가상 스레드
public void generate(Long userId) {
    String result;
    boolean acquired = false;
    try {
        acquired = claudePermits.tryAcquire(60, TimeUnit.SECONDS);   // ② 60초까지만 기다림
        if (!acquired) {
            log.warn("[AI] 자리 없음 — 60초 대기 초과 userId={}", userId);
            return;                                                 // 실패 처리(상태 표시 등)
        }
        result = aiClient.call(...);                                // ① 동시 20개, 트랜잭션 밖
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
    } finally {
        if (acquired) claudePermits.release();                      // 얻었을 때만, 반드시 놓음
    }
    resultWriter.save(userId, result);                              // ③ 짧은 트랜잭션(별도 빈의 @Transactional)
}
```

1. 세마포어는 **`tryAcquire(시간)`** — 무한 대기 `acquire()` 는 몰릴 때 끝없이 쌓인다.
2. **`finally` 에서, 얻었을 때만** `release()` — 못 얻었는데 놓으면 허가 수가 늘어난다.
3. AI 호출은 **트랜잭션 밖**, 저장만 **다른 빈의 `@Transactional`** 메서드로(자기 호출이면 프록시를 안 거쳐 트랜잭션이 안 걸림 — 함정 C-1).
4. **공정 모드**(`new Semaphore(20, true)`) — 새치기가 되면 「최대 60초 대기」 약속이 깨진다.
5. 덧붙이면 좋은 것(결정 §39):
   - 자리는 **실제 요청 한 번** 단위로 쥔다. 재시도 사이 쉬는 동안 쥐고 있으면 안 쓰는 자리가 남을 막는다.
   - 자리 대기 초과로 포기한 요청은 **재시도하지 않는다** — 「줄이 길다」는 신호에 다시 줄을 서면 줄이 더 길어진다.
   - **응답 대기 초과도 재시도하지 않는다** — 공급사는 처리 중인데 느린 것이라, 같은 시간을 또 기다리고 공급사에 일만 더 쌓인다. 연결 거부·연결 시간 초과(닿지 못함)만 재시도한다.
