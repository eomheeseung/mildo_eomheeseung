# 01. DB 동시성 — 문제

답지: [`../answers/01-db-concurrency.md`](../answers/01-db-concurrency.md)

단원마다 손으로 쓰는 문제 3개 — **1 빈칸 → 2 뼈대만 보고 본문 → 3 요구사항만 보고 처음부터.**

---

## 단원 1. 갱신 분실 — 잔액 적립

### 1단계 — 빈칸

```java
public interface TokenAccountRepository extends JpaRepository<TokenAccount, Long> {

    /* ① */
    @Query("SELECT ta FROM TokenAccount ta WHERE ta.userId = :userId")
    Optional<TokenAccount> findByUserIdForUpdate(@Param("userId") Long userId);
}

@Service
public class TokenLedgerService {

    /* ② */
    public void earn(Long userId, long amount) {
        TokenAccount account = /* ③ */ ;
        account.addFree(amount);
    }
}
```

### 2단계 — 뼈대만 보고 본문

어노테이션과 본문을 채워라. 「출석 +2」와 「이벤트 +3」이 같은 순간 와도 둘 다 반영돼야 한다.

```java
public interface TokenAccountRepository extends JpaRepository<TokenAccount, Long> {
    // 잠그고 읽는다
    Optional<TokenAccount> findByUserIdForUpdate(Long userId);
}

@Service
@RequiredArgsConstructor
public class TokenLedgerService {
    private final TokenAccountRepository tokenAccountRepository;

    public void earn(Long userId, long amount) { }

    // 잔액이 모자라면 IllegalStateException
    public void spend(Long userId, long amount) { }
}
```

### 3단계 — 처음부터

요구사항: 회원마다 잔액 행이 하나 있다(이미 있다고 가정). 적립과 차감이 동시에 와도 값이 사라지지 않고, 차감은 잔액이 모자라면 실패한다.
엔티티(`TokenAccount`), 리포지토리, 서비스(`earn`·`spend`)를 처음부터 써라.

---

## 단원 2. 조건부 UPDATE — 2시간에 한 번만 푸시

### 1단계 — 빈칸

```sql
-- 1행 = 내가 지금 보낸다 / 0행 = 누가 이미 보냈거나 아직 2시간 안
UPDATE profile_view_push_state
   SET last_pushed_at = :now
 WHERE user_id = :userId
   AND /* ① */ ;

-- 처음 보내는 회원: 행이 없을 때만 들어간다
/* ② */ INTO profile_view_push_state (user_id, last_pushed_at) VALUES (:userId, :now);
```

### 2단계 — 뼈대만 보고 본문

쿼리 두 개와 서비스 본문을 채워라. 같은 회원을 여러 명이 동시에 봐도 `true` 는 한 번만 나와야 한다.

```java
public interface ProfileViewPushStateRepository extends JpaRepository<ProfileViewPushState, Long> {

    // 2시간 지났으면 시각을 갱신하고 1, 아니면 0
    int claimIfStale(Long userId, LocalDateTime now, LocalDateTime cooldownBefore);

    // 행이 없을 때만 넣고 1, 있으면 0
    int insertIfAbsent(Long userId, LocalDateTime now);
}

@Service
@RequiredArgsConstructor
public class ProfileViewPushGate {
    private final ProfileViewPushStateRepository repository;

    // true = 지금 푸시를 보내도 된다
    @Transactional
    public boolean tryClaim(Long userId, LocalDateTime now) { }
}
```

### 3단계 — 처음부터

요구사항: 「조회해서 2시간 지났으면 갱신하고 보낸다」를 먼저 **틀린 버전(조회 후 판단)** 으로 쓰고, 두 요청이 둘 다 통과하는 타임라인을 주석으로 그린 뒤,
**맞는 버전(판단과 차지가 한 문장)** 으로 다시 써라.

---

## 단원 3. 없는 행의 갭 락 — 계정 첫 생성

### 1단계 — 빈칸

```java
@Transactional
public TokenAccount getOrCreateAccount(Long userId) {
    if (/* ① */) {
        /* ② */ ;
    }
    return /* ③ */
            .orElseThrow(() -> new IllegalStateException("베리 계정 확보 실패: userId=" + userId));
}

@Modifying
@Query(value = /* ④ */, nativeQuery = true)
int insertIgnore(@Param("userId") Long userId, @Param("now") LocalDateTime now);
```

### 2단계 — 뼈대만 보고 본문

리포지토리 세 메서드의 어노테이션·쿼리와 서비스 본문을 채워라.

```java
public interface TokenAccountRepository extends JpaRepository<TokenAccount, Long> {

    // 잠그지 않고 있는지만 본다
    boolean existsByUserId(Long userId);

    // 없을 때만 0원 계정을 넣는다(중복이면 조용히 0행). 시각은 파라미터로
    int insertIgnore(Long userId, LocalDateTime now);

    // 잠그고 읽는다
    Optional<TokenAccount> findByUserIdForUpdate(Long userId);
}

@Transactional
public TokenAccount getOrCreateAccount(Long userId) { }
```

### 3단계 — 처음부터

요구사항: 「없으면 만들고 잠근다」를 처음부터. 아래를 지키고, 지켜지는 이유를 주석으로 적어라.
1. 첫 적립 두 건이 동시에 와도 데드락·중복 행이 없다
2. 이미 계정이 있는 회원의 동시 적립에서 새 데드락을 만들지 않는다
3. 엔티티의 `user_id` 유니크 제약까지 쓴다

---

## 단원 4. 데드락 — 방 입장 기록

### 1단계 — 빈칸

방에 들어올 때 방문자 행을 남기고, 30분 안에 다시 들어온 거면 입장 알림을 생략한다. 같은 요청이 동시에 두 번 와도 데드락이 나지 않게 채워라.

```java
@Transactional(propagation = /* ① 방 화면 트랜잭션과 분리 */)
public Visit record(Long roomId, Long userId, LocalDateTime now, Duration cooldown) {
    boolean inserted = false;
    if (/* ② */) {
        inserted = talkVisitorRepository.insertIgnore(roomId, userId, now) > 0;
    }
    int touched = talkVisitorRepository.touchEnteredIfStale(roomId, userId, now, /* ③ */);
    return new Visit(inserted, touched > 0);
}
```

### 2단계 — 뼈대만 보고 본문

리포지토리 쿼리 둘과 `record` 본문, 호출부의 실패 처리를 채워라.

```java
public interface TalkVisitorRepository extends JpaRepository<TalkVisitor, TalkVisitorId> {

    boolean existsByRoomIdAndUserId(Long roomId, Long userId);

    // (room_id, user_id) 가 없을 때만 넣는다
    int insertIgnore(Long roomId, Long userId, LocalDateTime now);

    // 마지막 입장이 notBefore 보다 오래됐거나 없을 때만 now 로 갱신 → 1이면 알린다
    int touchEnteredIfStale(Long roomId, Long userId, LocalDateTime now, LocalDateTime notBefore);
}

// TalkVisitTracker
@Transactional(propagation = Propagation.REQUIRES_NEW)
public Visit record(Long roomId, Long userId, LocalDateTime now, Duration cooldown) { }

// TalkService — 기록이 실패해도 방 화면은 열려야 한다
public TalkRoomResponse getRoom(Long roomId, User me) {
    Visit visit = /* 여기 */ ;
    ...
}
```

### 3단계 — 처음부터

요구사항: 먼저 **데드락이 나는 버전**(무조건 `INSERT IGNORE` 후 `UPDATE`)을 쓰고, 두 요청의 락 타임라인을 주석으로 그려라(어느 줄에서 어떤 락을 잡고 누구를 기다리나).
그다음 **고친 버전**을 쓰고, 네 조건 중 무엇을 깼는지 주석 한 줄.

---

## 단원 5. 트랜잭션 경계 — 커밋 뒤에 알리기

### 1단계 — 빈칸

```java
private void afterCommit(Runnable task) {
    if (/* ① */) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void /* ② */() {
                task.run();
            }
        });
    } else {
        /* ③ */
    }
}
```

### 2단계 — 뼈대만 보고 본문

알림을 저장하고 푸시를 보낸다. 푸시의 배지 숫자(안 읽은 개수)에 **방금 저장한 알림이 포함돼야** 한다. 본문을 채워라.

```java
@Service
@RequiredArgsConstructor
public class NotificationDispatcher {
    private final NotificationRepository notificationRepository;
    private final PushService pushService;          // sendToUser 는 @Async, 안에서 안 읽은 개수를 센다

    @Transactional
    public void dispatch(Long userId, String message) { }

    private void afterCommit(Runnable task) { }
}
```

### 3단계 — 처음부터

요구사항: 「가입 → 회원 저장 → AI 로 페르소나 생성(최대 40초) → 페르소나 저장 → 가입 축하 푸시」 + 「가입 보상 적립(실패해도 가입은 유지)」을 클래스·메서드로 짜라.
AI 호출은 어떤 트랜잭션 안에도 없어야 하고, 푸시는 저장 커밋 뒤여야 한다. 트랜잭션이 시작·끝나는 곳을 주석으로 표시.

---

## 단원 6. 인덱스와 실행 계획 — 필요한 칸만, 등호로

### 1단계 — 빈칸

홈 카드에는 후보의 **성격 한 줄**만 필요하다. 페르소나 엔티티(LONGTEXT 9칸)를 통째로 읽지 않게 채워라.

```java
public interface PersonaCardView {
    Long getUserId();
    String /* ① */();
}

public interface PersonaRepository extends JpaRepository<Persona, Long> {

    @Query("SELECT p.user.id AS /* ② */, p.personality AS /* ③ */ " +
           "FROM Persona p WHERE p.user.id IN :userIds")
    List</* ④ */> findCardViews(@Param("userIds") Collection<Long> userIds);
}
```

### 2단계 — 뼈대만 보고 본문

아래 DELETE 는 `(round, rank)` 복합 인덱스가 있는데도 `user_id` 인덱스로 570만 행을 훑었다. 지우는 대상은 그대로 두고, **회차마다 `=` 로 묻고 반복은 코드가 하도록** 바꿔라.

```sql
-- 원래
DELETE FROM saved_numbers
WHERE round <= :cutoff AND rank IS NULL AND user_id BETWEEN 1 AND 100
LIMIT 10000;
```

```java
public void purge(int cutoff) {
    // MIN(round) 부터 cutoff 까지 회차마다, 1만 건 지워지면 같은 회차 다시
}

// 회차 하나에서 최대 1만 건. 옵티마이저가 다른 인덱스를 고르지 못하게
int deleteRoundBatch(int round);
```

### 3단계 — 처음부터

요구사항: 「홈 테마 화면은 후보의 축 점수 4개만 쓴다」. 필요한 칸만 읽는 프로젝션 + 리포지토리 메서드를 쓰고,
이 조회를 `EXPLAIN` 했을 때 **기대하는 결과**(어느 인덱스, `type`, `Extra` 에 무엇이 나오면 좋은가)를 주석으로 적어라.
