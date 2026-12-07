# 01. DB 동시성 — 답지

문제: [`../problems/01-db-concurrency.md`](../problems/01-db-concurrency.md) · 근거: [DB 동시성 문서](../../docs/design/db-concurrency-and-index.md), [함정](../../docs/ops/pitfalls.md)

이름·문법은 달라도 됩니다. **「빠지면 틀린 것」** 이 다 지켜졌는지로 채점합니다.

---

## 단원 1. 갱신 분실 — 잔액 적립

### 1단계

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)                                   // ①
...
@Transactional                                                          // ②
...
TokenAccount account = tokenAccountRepository.findByUserIdForUpdate(userId).orElseThrow();   // ③
```

### 2단계

```java
public interface TokenAccountRepository extends JpaRepository<TokenAccount, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ta FROM TokenAccount ta WHERE ta.userId = :userId")
    Optional<TokenAccount> findByUserIdForUpdate(@Param("userId") Long userId);
}

@Transactional
public void earn(Long userId, long amount) {
    TokenAccount account = tokenAccountRepository.findByUserIdForUpdate(userId).orElseThrow();
    account.addFree(amount);                          // 변경 감지 → 커밋 때 UPDATE
}

@Transactional
public void spend(Long userId, long amount) {
    TokenAccount account = tokenAccountRepository.findByUserIdForUpdate(userId).orElseThrow();
    if (account.getBalance() < amount) {
        throw new IllegalStateException("잔액 부족");
    }
    account.deduct(amount);
}
```

### 3단계

```java
@Entity
@Table(name = "token_account",
       uniqueConstraints = @UniqueConstraint(name = "uk_token_account_user", columnNames = "user_id"))
public class TokenAccount {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private long balance;

    @Version                 // 안전망: 잠금을 빼먹은 경로가 생기면 조용히 덮지 않고 예외로 드러남
    private long version;

    public void earn(long amount) { this.balance += amount; }

    public void spend(long amount) {
        if (balance < amount) throw new IllegalStateException("잔액 부족");
        this.balance -= amount;
    }
}
```
(리포지토리·서비스는 2단계와 같음)

**빠지면 틀린 것**
1. 읽기가 **`PESSIMISTIC_WRITE`(FOR UPDATE)**. 일반 `findByUserId` 로 읽고 계산해 쓰면 틀림 — RR 은 갱신 분실을 못 막는다.
2. 읽기·검사·쓰기가 **한 트랜잭션** 안(`@Transactional` 없으면 락이 문장 끝에 풀림).
3. 잔액 검사가 **잠근 뒤** 읽은 값으로(잠그기 전 값으로 검사하면 동시 차감 둘이 다 통과).
- 대안 정답: `UPDATE token_account SET balance = balance - :amt WHERE user_id = :uid AND balance >= :amt` 후 영향 행 수 0 이면 잔액 부족 — 읽은 값으로 계산하지 않으므로 갱신 분실이 없다.

---

## 단원 2. 조건부 UPDATE — 2시간에 한 번만 푸시

### 1단계

```sql
AND last_pushed_at <= :cooldownBefore        -- ① cooldownBefore = now - 2시간
INSERT IGNORE                                -- ②
```

### 2단계

```java
@Modifying
@Query(value = "UPDATE profile_view_push_state SET last_pushed_at = :now " +
               "WHERE user_id = :userId AND last_pushed_at <= :cooldownBefore", nativeQuery = true)
int claimIfStale(@Param("userId") Long userId, @Param("now") LocalDateTime now,
                 @Param("cooldownBefore") LocalDateTime cooldownBefore);

@Modifying
@Query(value = "INSERT IGNORE INTO profile_view_push_state (user_id, last_pushed_at) VALUES (:userId, :now)",
       nativeQuery = true)
int insertIfAbsent(@Param("userId") Long userId, @Param("now") LocalDateTime now);

@Transactional
public boolean tryClaim(Long userId, LocalDateTime now) {
    if (!repository.existsById(userId)) {                     // 잠그지 않는 확인
        return repository.insertIfAbsent(userId, now) == 1;   // 처음: 넣은 쪽만 true. 0 이면 방금 누가 보냄 → false
    }
    return repository.claimIfStale(userId, now, now.minusHours(2)) == 1;
}
```

**빠지면 틀린 것**
1. 「2시간 지났나」가 **UPDATE 의 WHERE 안**에 있다. 영향 행 수(1/0)로 보낼지 정한다.
2. 처음 보내는 회원은 **유니크(PK) + `INSERT IGNORE`** 로 한 명만 통과.
3. **없는 행에 UPDATE 를 먼저 치지 않는다** — 행이 없을 때 `UPDATE … WHERE user_id = ?` 는 RR 에서 **갭 락**을 잡는다. 두 요청이 같이 그러고 둘 다 `INSERT IGNORE` 하면 단원 3 과 같은 데드락이다. 그래서 존재 확인으로 가른다.
   - 참고: 밀도 실제 코드는 「UPDATE 먼저 → 0 이면 INSERT IGNORE」 순서다. 가입 24시간 안 회원은 건너뛰고 행은 첫 푸시 뒤 계속 남아 겹칠 일이 드물지만, 모양은 이 위험을 갖고 있다 — 단원 3 을 풀고 나면 보이는 지점.

### 3단계

```java
// ❌ 틀린 버전 — 조회 후 판단
@Transactional
public boolean tryClaimWrong(Long userId, LocalDateTime now) {
    ProfileViewPushState s = repository.findById(userId).orElseThrow();    // 일반 SELECT(스냅샷, 락 없음)
    if (s.getLastPushedAt().isAfter(now.minusHours(2))) return false;
    s.setLastPushedAt(now);
    return true;
}
// 요청 A: SELECT → 3시간 전 → "보내도 됨"
// 요청 B: SELECT → 3시간 전 → "보내도 됨"   ← A 가 아직 안 썼다
// 요청 A: UPDATE, true → 푸시
// 요청 B: UPDATE, true → 푸시               ← 두 번 나감. 오류 없음

// ✅ 맞는 버전 — 판단과 차지가 한 문장
@Transactional
public boolean tryClaim(Long userId, LocalDateTime now) {
    return repository.claimIfStale(userId, now, now.minusHours(2)) == 1;
}
// 요청 A: UPDATE … WHERE 2시간 지남 → 행 X 락, 1행 → true
// 요청 B: 같은 행 X 락 대기 → A 커밋 뒤 최신 값으로 WHERE 다시 판단 → 0행 → false
```

**빠지면 틀린 것**: 타임라인에 「**둘 다 쓰기 전에 읽었다**」가 보일 것. 맞는 버전에서 뒤에 온 쪽이 **최신 값으로 다시 판단**하는 이유(UPDATE 는 잠금 읽기)가 있을 것.

---

## 단원 3. 없는 행의 갭 락 — 계정 첫 생성

### 1단계

```java
!tokenAccountRepository.existsByUserId(userId)                       // ①
tokenAccountRepository.insertIgnore(userId, LocalDateTime.now())     // ②
tokenAccountRepository.findByUserIdForUpdate(userId)                 // ③
"INSERT IGNORE INTO token_account (user_id, paid_balance, free_balance, version, created_at, updated_at) " +
"VALUES (:userId, 0, 0, 0, :now, :now)"                              // ④
```

### 2단계

```java
boolean existsByUserId(Long userId);                                  // 파생 쿼리 — 일반 SELECT, 락 없음

@Modifying
@Query(value = "INSERT IGNORE INTO token_account (user_id, paid_balance, free_balance, version, created_at, updated_at) " +
               "VALUES (:userId, 0, 0, 0, :now, :now)", nativeQuery = true)
int insertIgnore(@Param("userId") Long userId, @Param("now") LocalDateTime now);

@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("SELECT ta FROM TokenAccount ta WHERE ta.userId = :userId")
Optional<TokenAccount> findByUserIdForUpdate(@Param("userId") Long userId);

@Transactional
public TokenAccount getOrCreateAccount(Long userId) {
    if (!tokenAccountRepository.existsByUserId(userId)) {
        tokenAccountRepository.insertIgnore(userId, LocalDateTime.now());
    }
    return tokenAccountRepository.findByUserIdForUpdate(userId)
            .orElseThrow(() -> new IllegalStateException("베리 계정 확보 실패: userId=" + userId));
}
```

### 3단계 — 빠지면 틀린 것

1. **없는 행에 `FOR UPDATE` 를 먼저 걸지 않는다.** (`findByUserIdForUpdate(...).orElseGet(save)` 는 틀림 — 둘 다 갭 락을 쥐고 통과해 INSERT 에서 데드락.)
2. 행을 **먼저 만들고**(유니크 + `INSERT IGNORE`) **그다음 잠근다** → `FOR UPDATE` 가 항상 레코드 락 → 줄을 선다.
3. **있는 계정엔 `INSERT IGNORE` 를 치지 않는다**(존재 확인으로 가름) — 쳤다면 중복 검사가 공유 락을 남겨, 뒤의 `FOR UPDATE` 승격에서 동시 적립끼리 데드락.
4. `user_id` 에 **유니크 제약**.
5. 주석: 존재 확인은 스냅샷이라 방금 생긴 행을 못 볼 수 있지만, 그때 `INSERT IGNORE` 는 0행이고 `FOR UPDATE` 가 최신 판을 읽으므로 결과가 같다.
- 시각은 `NOW()` 대신 파라미터(로컬 UTC·운영 KST 차이, 결정 §6).

---

## 단원 4. 데드락 — 방 입장 기록

### 1단계

```java
Propagation.REQUIRES_NEW                                               // ①
!talkVisitorRepository.existsByRoomIdAndUserId(roomId, userId)         // ②
now.minus(cooldown)                                                    // ③
```

### 2단계

```java
@Modifying
@Query(value = "INSERT IGNORE INTO talk_visitors (room_id, user_id, first_visited_at) VALUES (:roomId, :userId, :now)",
       nativeQuery = true)
int insertIgnore(@Param("roomId") Long roomId, @Param("userId") Long userId, @Param("now") LocalDateTime now);

@Modifying
@Query(value = "UPDATE talk_visitors SET last_entered_at = :now " +
               "WHERE room_id = :roomId AND user_id = :userId " +
               "AND (last_entered_at IS NULL OR last_entered_at < :notBefore)", nativeQuery = true)
int touchEnteredIfStale(@Param("roomId") Long roomId, @Param("userId") Long userId,
                        @Param("now") LocalDateTime now, @Param("notBefore") LocalDateTime notBefore);

@Transactional(propagation = Propagation.REQUIRES_NEW)
public Visit record(Long roomId, Long userId, LocalDateTime now, Duration cooldown) {
    boolean inserted = false;
    if (!talkVisitorRepository.existsByRoomIdAndUserId(roomId, userId)) {
        inserted = talkVisitorRepository.insertIgnore(roomId, userId, now) > 0;
    }
    int touched = talkVisitorRepository.touchEnteredIfStale(roomId, userId, now, now.minus(cooldown));
    return new Visit(inserted, touched > 0);
}

// TalkService
Visit visit;
try {
    visit = talkVisitTracker.record(roomId, me.getId(), now, ENTER_COOLDOWN);   // 다른 빈 → 프록시 → REQUIRES_NEW 적용
} catch (RuntimeException e) {
    log.warn("[TALK] 방문 기록 실패 — 방은 연다 roomId={} userId={}", roomId, me.getId(), e);
    visit = Visit.NONE;
}
```

**빠지면 틀린 것**
1. 있는 행엔 `INSERT IGNORE` 를 치지 않는다(존재 확인).
2. 기록은 **별도 트랜잭션**(`REQUIRES_NEW`) + 호출부에서 **실패를 삼킴** — 안쪽 예외가 바깥 트랜잭션을 rollback-only 로 만들지 않게, 방 화면이 500 이 되지 않게.
3. `record` 는 **다른 빈**에 있어야 한다(같은 클래스에서 부르면 프록시를 안 거쳐 `REQUIRES_NEW` 가 무시됨).
- 알림 여부 판단(30분)이 UPDATE 의 WHERE 안 — 두 기기 동시 입장에도 하나만 알림(단원 2 와 같은 원리).

### 3단계

```java
// ❌ 데드락 버전 — 같은 요청이 동시에 두 번 오면
@Transactional
public boolean enterWrong(Long roomId, Long userId, LocalDateTime now) {
    talkVisitorRepository.insertIgnore(roomId, userId, now);                 // 이미 있는 행 → 공유(S) 락
    return talkVisitorRepository.touchEnteredIfStale(roomId, userId, now, now.minusMinutes(30)) > 0;   // 배타(X) 필요
}
// tx1  INSERT IGNORE (이미 있음) → S 락 쥠
// tx2  INSERT IGNORE (이미 있음) → S 락 쥠      ← S 끼리는 같이 쥔다
// tx1  UPDATE → X 필요 → tx2 의 S 때문에 대기
// tx2  UPDATE → X 필요 → tx1 의 S 때문에 대기  → 고리 → InnoDB 가 한쪽 롤백

// ✅ 고친 버전 — 2단계의 record 와 같음
// 깬 조건: 점유 대기 — 공유 락을 쥔 채 배타 락을 기다리는 단계(승격) 자체를 없앴다
```

**빠지면 틀린 것**: 타임라인에 **S 락 둘 → 둘 다 X 대기**가 보일 것. 「깬 조건 = 점유 대기(승격 제거)」.

---

## 단원 5. 트랜잭션 경계 — 커밋 뒤에 알리기

### 1단계

```java
TransactionSynchronizationManager.isSynchronizationActive()     // ①
afterCommit                                                     // ②
task.run();                                                     // ③
```

### 2단계

```java
@Transactional
public void dispatch(Long userId, String message) {
    notificationRepository.save(Notification.of(userId, message));
    afterCommit(() -> pushService.sendToUser(userId, message));   // 커밋 뒤에 넘김 → 푸시 스레드가 새 행을 본다
}

private void afterCommit(Runnable task) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                task.run();
            }
        });
    } else {
        task.run();
    }
}
```

**빠지면 틀린 것**: 푸시 호출이 **커밋 뒤**. `save` 다음 줄에서 바로 `sendToUser` 를 부르면 틀림 — `@Async` 는 커밋을 기다리지 않고, 푸시 스레드는 새 트랜잭션이라 커밋 전 INSERT 가 안 보인다(함정 C-4).
- 덧붙이면 좋은 것: `@TransactionalEventListener(AFTER_COMMIT)` 안에서 이 헬퍼를 부르면 이미 커밋이 끝나 등록한 작업이 **영영 안 돈다**(함정 C-5).

### 3단계

```java
@Service @RequiredArgsConstructor
public class SignupService {
    private final UserRepository userRepository;
    private final PersonaJob personaJob;
    private final ApplicationEventPublisher events;

    @Transactional                                       // tx1 시작
    public Long signup(SignupRequest req) {
        User user = userRepository.save(User.from(req));
        events.publishEvent(new SignedUpEvent(user.getId()));
        afterCommit(() -> personaJob.generate(user.getId()));   // 커밋 뒤에 비동기 시작
        return user.getId();                             // → 202 + 상태 조회 주소
    }                                                    // tx1 커밋
}

@Component @RequiredArgsConstructor
public class PersonaJob {
    private final AiClient aiClient;
    private final PersonaWriter personaWriter;
    private final PushService pushService;

    @Async                                               // 트랜잭션 없음
    public void generate(Long userId) {
        String persona = aiClient.generatePersona(userId);   // 40초 — 커넥션·락을 쥐지 않음
        personaWriter.save(userId, persona);                 // tx2 (짧게)
        pushService.sendToUser(userId, "가입을 축하해요");      // tx2 커밋 뒤
    }
}

@Component @RequiredArgsConstructor
public class PersonaWriter {
    @Transactional                                       // tx2 시작·끝
    public void save(Long userId, String persona) { ... }
}

@Component @RequiredArgsConstructor
public class SignupRewardListener {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)   // tx3 — 가입 커밋 뒤 별도
    public void on(SignedUpEvent e) {
        try {
            ledger.earn(e.userId(), SIGNUP_REWARD);
        } catch (RuntimeException ex) {
            log.warn("[SIGNUP] 보상 적립 실패 — 가입은 유지 userId={}", e.userId(), ex);
        }
    }
}
```

**빠지면 틀린 것**
1. **AI 호출이 어떤 `@Transactional` 안에도 없다.**
2. AI 결과 저장은 **짧은 별도 트랜잭션**, 그리고 **다른 빈**(자기 호출이면 프록시를 안 거쳐 트랜잭션이 안 걸림).
3. 푸시는 **저장 커밋 뒤**.
4. 보상 적립은 **가입 커밋 뒤 별도 트랜잭션**이고, 실패해도 가입은 이미 커밋돼 산다.
- 덧붙이면 좋은 것: 삼킬 메서드 **안쪽 호출 대상**에 `@Transactional`(REQUIRED)이 붙어 있으면 예외 순간 rollback-only 가 표시돼 커밋 때 `UnexpectedRollbackException` 이 난다(결정 §3).

---

## 단원 6. 인덱스와 실행 계획 — 필요한 칸만, 등호로

(연습용 모델입니다 — 칼럼 이름은 실제와 다를 수 있습니다.)

### 1단계

```java
String getPersonality();     // ①
userId                       // ②  (별칭이 게터 이름과 같아야 매핑된다)
personality                  // ③
PersonaCardView              // ④
```

### 2단계

```java
public void purge(int cutoff) {
    Integer min = repository.findMinRound();
    if (min == null) return;
    for (int round = min; round <= cutoff; round++) {
        while (repository.deleteRoundBatch(round) == 10_000) {
            // 1만 건 꽉 찼으면 같은 회차에 더 있을 수 있다 → 다시
        }
    }
}
```

```sql
-- deleteRoundBatch(round): 지울 id 를 (round, rank) 인덱스로 고정해서 고르고, 그 id 로 지운다
DELETE t FROM saved_numbers t
JOIN (
    SELECT id FROM saved_numbers FORCE INDEX (idx_round_rank)
    WHERE round = :round AND rank IS NULL AND user_id BETWEEN 1 AND 100
    LIMIT 10000
) x ON t.id = x.id;
```

**빠지면 틀린 것**
1. `round <= cutoff` 범위를 **회차마다 `round = ?`** 로 쪼갠다 — 복합 인덱스는 앞 칼럼이 등호여야 뒤 칼럼(`rank`)까지 쓴다.
2. 반복은 **애플리케이션**이 한다(1만 건이면 같은 회차 다시).
3. 지우는 대상은 원래와 같다(`rank IS NULL`, `user_id` 범위 유지).
- 덧붙이면 좋은 것: 데이터가 줄자 같은 `=` 쿼리도 옵티마이저가 다시 `user_id` 인덱스를 골랐다 → MariaDB 는 단일 테이블 DELETE 에 인덱스 힌트를 못 써서 **id 를 고르는 서브쿼리에 `FORCE INDEX`**. 새 인덱스는 만들지 않았다(대형 테이블 쓰기 비용).

### 3단계

```java
public interface PersonaAxisView {
    Long getUserId();
    Integer getAxisA();
    Integer getAxisB();
    Integer getAxisC();
    Integer getAxisD();
}

@Query("SELECT p.user.id AS userId, p.axisA AS axisA, p.axisB AS axisB, p.axisC AS axisC, p.axisD AS axisD " +
       "FROM Persona p WHERE p.user.id IN :userIds")
List<PersonaAxisView> findAxisViews(@Param("userIds") Collection<Long> userIds);

// 기대하는 EXPLAIN:
//  - key = user_id 인덱스(유니크면 type=range 또는 eq_ref 성격), rows ≈ 후보 수
//  - 엔티티 전체가 아니라 5칸만 읽으므로 LONGTEXT 칸의 페이지를 안 읽는다
//  - (user_id, axis_a..d) 복합 인덱스가 있으면 Extra=Using index(커버링) — 테이블 본체를 안 간다.
//    다만 인덱스는 쓰기 비용·공간이 늘어나므로, 프로젝션만으로 충분히 빨라지면 인덱스는 만들지 않는다
```

**빠지면 틀린 것**
1. 엔티티(`List<Persona>`)가 아니라 **필요한 칸만** 담는 프로젝션.
2. `WHERE … IN` 의 칼럼(`user_id`)에 **인덱스가 있어야** 한다는 언급.
3. 커버링 인덱스는 **선택지**이지 기본이 아니다(쓰기 비용) — 먼저 칸을 줄이고 재서 판단.
