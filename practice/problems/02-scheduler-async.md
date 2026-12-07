# 02. 스케줄러와 비동기 — 문제

답지: [`../answers/02-scheduler-async.md`](../answers/02-scheduler-async.md)

단원마다 손으로 쓰는 문제 3개 — **1 빈칸 → 2 뼈대만 보고 본문 → 3 요구사항만 보고 처음부터.**

---

## 단원 7. `@Scheduled` 실행기

### 1단계 — 빈칸

```java
@Configuration
public class SchedulingConfig {

    static final int POOL_SIZE = 8;

    @Bean(name = /* ① */)
    public /* ② */ taskScheduler() {
        /* ② */ scheduler = new /* ② */();
        scheduler./* ③ */(POOL_SIZE);
        scheduler.setThreadNamePrefix(/* ④ */);
        return scheduler;
    }
}
```

### 2단계 — 뼈대만 보고 본문

웹소켓 하트비트용 `ThreadPoolTaskScheduler` 빈이 이미 두 개 있다. 예약 작업이 하트비트 스케줄러를 빌려 쓰거나 스레드 하나로 떨어지지 않게 채워라.

```java
@Configuration
public class SchedulingConfig {

    // 예약 작업 전용, 동시 8개, 로그에서 sched-N 으로 보이게
    public ThreadPoolTaskScheduler taskScheduler() { }
}
```

### 3단계 — 처음부터

요구사항: 설정 클래스와 **「느린 작업 하나가 다른 작업을 막지 않는다」 테스트**를 처음부터 써라.
- 테스트 컨텍스트: `@EnableScheduling`, 설정 클래스, 하트비트 흉내 `ThreadPoolTaskScheduler` 빈 둘, 작업 빈
- 작업 둘: `slow`(래치로 붙잡아 둠), `fast`(실행 횟수를 세고 스레드 이름 기록)
- 단언 둘: `slow` 가 붙잡힌 동안 `fast` 가 계속 돈다 / `fast` 스레드 이름이 `sched-` 로 시작

---

## 단원 8. `@Async` 실행기와 가상 스레드

### 1단계 — 빈칸

```java
@Configuration
public class AsyncConfig {

    @Bean(name = /* ① */)
    public SimpleAsyncTaskExecutor taskExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor(/* ② */);
        executor./* ③ */(true);
        return executor;
    }
}
```

### 2단계 — 뼈대만 보고 본문

AI 호출 앞의 세마포어. 동시 20개, 먼저 기다린 요청이 먼저, 60초 안에 자리를 못 받으면 포기(재시도 안 함). 본문을 채워라.

```java
@Component
public class AiCallLimiter {

    // 동시 20, 공정 모드
    private final Semaphore permits = /* 여기 */ ;

    // 자리를 받아 call 을 실행하고 결과를 돌려준다. 60초 안에 못 받으면 AiBusyException
    public <T> T run(Supplier<T> call) { }
}
```

### 3단계 — 처음부터

요구사항: AI 로 결과를 만들어 저장하는 `@Async` 작업을 처음부터 써라.
1. `@Async` 가 가상 스레드에서 돌게 하는 설정
2. AI 호출은 위 세마포어를 거치고, **트랜잭션 밖**
3. 저장만 짧은 트랜잭션 — 자기 호출로 `@Transactional` 이 무시되지 않게 클래스를 나눌 것
