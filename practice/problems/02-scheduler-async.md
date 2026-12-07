# 02. 스케줄러와 비동기 — 문제

답지: [`../answers/02-scheduler-async.md`](../answers/02-scheduler-async.md)

---

## 단원 7. `@Scheduled` 실행기

### 1단계 — 이해

7-1. 운영 로그의 예약 작업 스레드 이름이 전부 `pool-4-thread-1` 이었다. 무슨 뜻이고, 무엇이 문제인가?

7-2. `@Scheduled` 가 쓸 실행기를 Spring Framework 가 고르는 **순서 세 단계**는?

7-3. Spring Boot 의 기본 스케줄러 자동 설정은 언제 물러나나(back off)? 물러나지 않았을 때의 기본값도 왜 결국 「한 줄」인가?
(가상 스레드 켬 / 끔 두 경우)

7-4. 빈 이름을 `taskScheduler` 로 짓는 건 「Boot 빈을 오버라이드」한 것인가? 아니라면 무엇인가? 다른 이름으로 지으면?

7-5. 풀이 8이면 「작업 8개를 동시에」 돌릴 수 있다는 뜻인가, 「스레드 8개를 만든다」는 뜻인가? 9번째 작업은 어떻게 되나? 같은 작업이 자기 자신과 겹치나?

7-6. 왜 가상 스레드가 아니라 플랫폼 스레드 풀(8)로 골랐나? 두 가지 이상.

7-7. 직렬로 돌던 작업을 병렬로 바꾸면 새로 확인해야 할 것을 세 가지 이상.

### 2단계 — 빈칸

예약 작업이 스레드 8개짜리 풀에서 돌게 채워라.

```java
@Configuration
public class SchedulingConfig {

    static final int POOL_SIZE = 8;

    @Bean(name = /* ① */)
    public /* ② 클래스 */ taskScheduler() {
        /* ② 클래스 */ scheduler = new /* ② 클래스 */();
        scheduler./* ③ */(POOL_SIZE);
        scheduler.setThreadNamePrefix(/* ④ 로그에서 알아볼 이름 */);
        return scheduler;
    }
}
```

### 3단계 — 처음부터

요구사항: 웹소켓 하트비트용 `ThreadPoolTaskScheduler` 빈이 이미 두 개 있는 프로젝트다. 예약 작업이 하트비트 스케줄러를 빌려 쓰거나 한 줄로 떨어지지 않게 설정 클래스를 처음부터 쓰고,
**「느린 작업 하나가 다른 작업을 막지 않는다」를 확인하는 테스트의 시나리오**를 말로 적어라(어떤 작업 둘을 두고, 무엇을 세서, 무엇을 단언하나).

---

## 단원 8. `@Async` 실행기와 가상 스레드

### 1단계 — 이해

8-1. `@Async` 가 쓸 실행기를 고르는 순서 세 단계는? 마지막 단계 `SimpleAsyncTaskExecutor` 는 호출마다 무엇을 하나?

8-2. `spring.threads.virtual.enabled: true` 를 켰는데도 `@Async` 가 플랫폼 스레드로 돌았던 이유는?

8-3. 스케줄러에는 플랫폼 풀을, `@Async` 에는 가상 스레드를 고른 이유를 「작업 수가 무엇에 비례하나」로 설명하라.

8-4. 가상 스레드로 바꿀 때 확인해야 하는 「pinning」은 무엇이고, Java 21 에서 어떤 코드가 원인이 되나? 홈 후보 묶음에서는 어떻게 피했나?

8-5. 가상 스레드는 개수 제한이 없다. 그럼 `@Async` 작업이 수천 개 몰리면 무엇이 먼저 한계에 닿나? 밀도는 그 앞에 무엇을 두었나?

8-6. 스케줄러 작업이 `@Async` 메서드를 부르면 「풀 8」 상한이 적용되나?

8-7. AI 호출 앞의 세마포어(20)는 DB 커넥션 병목 때문인가? 아니라면 무엇을 지키나?

### 2단계 — 빈칸

`@Async` 가 호출마다 **가상 스레드**에서 돌게 채워라.

```java
@Configuration
public class AsyncConfig {

    @Bean(name = /* ① */)
    public SimpleAsyncTaskExecutor taskExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor(/* ② 스레드 이름 접두사 */);
        executor./* ③ */(true);
        return executor;
    }
}
```

### 3단계 — 처음부터

요구사항: AI 를 부르는 `@Async` 작업이 있다. 가상 스레드로 돌리되 ① AI 공급사 동시 호출은 20개로 묶고 ② 자리가 안 나면 60초까지만 기다리고 ③ DB 저장은 AI 응답 뒤 짧은 트랜잭션으로 하는 구조를 처음부터 써라.
(세마포어를 얻고 반드시 놓는 코드 모양, 트랜잭션이 어디서 시작하는지 포함)
