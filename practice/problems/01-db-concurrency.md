# 01. DB 동시성 — 문제

답지: [`../answers/01-db-concurrency.md`](../answers/01-db-concurrency.md)

---

## 단원 1. 격리 수준과 갱신 분실

### 1단계 — 이해

1-1. 더티 리드, 반복 불가능 읽기, 팬텀을 각각 한 문장으로 설명하라. 반복 불가능 읽기와 팬텀의 차이는?

1-2. READ COMMITTED 와 REPEATABLE READ 의 차이를 「스냅샷」이라는 말을 써서 한 문장으로.

1-3. MySQL·MariaDB 기본 격리 수준은? 그 수준에서 InnoDB 가 막지 **못하는** 현상 하나와 그 이유는?

1-4. 「SERIALIZABLE 로 올리면 갱신 분실도 막히니 제일 안전하지 않나?」에 답하라.

1-5. 아래 두 트랜잭션이 동시에 돌면 최종 잔액은? (처음 잔액 10)

```
tx1: SELECT balance → 10      tx2: SELECT balance → 10
tx1: UPDATE balance = 12       tx2: UPDATE balance = 13
tx1: COMMIT                    tx2: COMMIT
```

### 2단계 — 빈칸

잔액 적립에서 갱신 분실이 나지 않게 빈칸을 채워라.

```java
public interface TokenAccountRepository extends JpaRepository<TokenAccount, Long> {

    /* ① 어노테이션 */
    @Query("SELECT ta FROM TokenAccount ta WHERE ta.userId = :userId")
    Optional<TokenAccount> findByUserIdForUpdate(@Param("userId") Long userId);
}

@Service
public class TokenLedgerService {

    /* ② 어노테이션 */
    public void earn(Long userId, long amount) {
        TokenAccount account = /* ③ */ ;
        account.addFree(amount);
    }
}
```

### 3단계 — 처음부터

요구사항: 회원마다 잔액 행이 하나 있다(이미 있다고 가정). 「출석 +2」와 「이벤트 +3」이 같은 순간 들어와도 둘 다 반영돼야 한다.
엔티티·리포지토리·서비스 메서드를 처음부터 쓰고, **왜 그 방식인지 주석 두 줄**을 달아라.

---

## 단원 2. 충돌을 다루는 전략 고르기

### 1단계 — 이해

2-1. 비관적 락과 낙관적 락을 「언제 잠그나」로 비교하라. 충돌하면 각각 어떻게 되나?

2-2. 낙관적 락(`@Version`)을 쓸 때 **반드시 같이 있어야 하는 것**은? 그게 없어서 밀도에서 무슨 일이 있었나?

2-3. 비관적 락인데 `PESSIMISTIC_READ`(공유 락)가 아니라 `PESSIMISTIC_WRITE`(배타 락)를 고른 이유는?

2-4. 아래 넷 중 각 상황에 맞는 것을 골라라: 비관적 락 / 낙관적 락+재시도 / 조건부 UPDATE / 유니크 제약
- (가) 같은 결제 영수증이 두 번 처리되면 안 된다
- (나) 같은 사람에게 「프로필 조회」 푸시가 2시간에 한 번만 가야 한다
- (다) 잔액을 읽고 계산해서 고친다. 충돌이 실제로 자주 난다
- (라) 충돌이 거의 없는 게시글 수정. 지면 사용자가 다시 저장해도 된다

### 2단계 — 빈칸

같은 사람을 여러 명이 동시에 봐도 푸시가 한 번만 나가게, 「2시간 지났나 판단 + 차지」를 **한 문장**으로 만들어라.

```sql
-- 1행 = 내가 지금 보낸다 / 0행 = 누가 이미 보냈거나 아직 2시간 안
UPDATE profile_view_push_state
   SET last_pushed_at = :now
 WHERE user_id = :userId
   AND /* ① */ ;

-- 처음 보내는 회원: 행이 없을 때만 들어간다
/* ② */ INTO profile_view_push_state (user_id, last_pushed_at) VALUES (:userId, :now);
```

### 3단계 — 처음부터

요구사항: 「확인 후 행동(check-then-act)」 코드를 하나 쓰고(예: 조회해서 2시간 지났으면 UPDATE), 동시에 두 요청이 오면 왜 둘 다 통과하는지 타임라인으로 그려라.
그다음 그 코드를 조건부 UPDATE 한 문장으로 고쳐 써라.

---

## 단원 3. 없는 행은 잠글 수 없다 — 갭 락

### 1단계 — 이해

3-1. 갭은 DB 안에서 어떻게 존재하나? 「DELETE 로 빈칸이 생긴 것」이 아닌 이유는?

3-2. `SELECT … WHERE user_id = 7 FOR UPDATE` 에서 7번 행이 **있을 때**와 **없을 때** 잡히는 락은 각각?

3-3. 갭 락끼리는 서로 막나? INSERT 는 갭 락에 막히나? 이 두 성질이 합쳐지면 무슨 일이 나나?

3-4. 같은 경합이 READ COMMITTED 였다면 어떤 오류로 나타났을까? 밀도에서 이걸 몰라서 생긴 오판은?

3-5. `token_account.user_id` 인덱스에 「중간 INSERT」가 일어나는 이유는? (PK `id` 는 늘 끝에 붙는데)

### 2단계 — 빈칸

첫 적립 두 건이 동시에 와도 데드락이 나지 않게 채워라. 쓸 수 있는 메서드: `existsByUserId`, `insertIgnore`, `findByUserIdForUpdate`.

```java
@Transactional
public TokenAccount getOrCreateAccount(Long userId) {
    if (/* ① */) {
        /* ② */ ;
    }
    return /* ③ */
            .orElseThrow(() -> new IllegalStateException("베리 계정 확보 실패: userId=" + userId));
}
```

그리고 `insertIgnore` 의 네이티브 쿼리를 써라.

```java
@Modifying
@Query(value = /* ④ */, nativeQuery = true)
int insertIgnore(@Param("userId") Long userId, @Param("now") LocalDateTime now);
```

### 3단계 — 처음부터

요구사항: 「없으면 만들고 잠근다」를 처음부터 짜라. 조건 셋을 지킬 것.
1. 첫 적립 두 건이 동시에 와도 데드락·중복 행이 없다
2. **이미 계정이 있는 회원**의 동시 적립에서 새 데드락을 만들지 않는다
3. 왜 1과 2가 지켜지는지 주석으로 설명한다

---

## 단원 4. 데드락 네 조건

### 1단계 — 이해

4-1. 코프먼 네 조건을 쓰고, 각각 InnoDB 에서 무엇에 해당하는지 한 줄씩.

4-2. 「네 조건 중 하나만 깨도 된다」 — 아래를 어느 조건을 깬 것인지 짝지어라.
- (가) 잔액은 모든 경로가 같은 잠금 입구 하나로 잠근다
- (나) 있는 행에는 `INSERT IGNORE` 를 치지 않는다
- (다) InnoDB 가 고리를 찾아 한쪽을 롤백한다
- (라) 일반 SELECT 는 MVCC 로 락 없이 읽는다

4-3. 코드에 `FOR SHARE` 가 한 줄도 없는데 공유(S) 락이 잡히는 경우 두 가지는?

4-4. 공유 락과 배타 락의 호환표를 그려라. 「S 락 = 읽기 락」이 InnoDB 에서 오해인 이유는?

4-5. DB 가 **탐지하지 못하는** 교착은 어떤 모양인가? 그때는 어떤 오류로, 얼마 만에 끝나나?

### 2단계 — 빈칸

밀도 TALK 입장 데드락(하루 77건)의 타임라인을 완성하라.

```
tx1  INSERT IGNORE (이미 있는 행) → 그 행에 /* ① */ 락
tx2  INSERT IGNORE (이미 있는 행) → 같은 행에 /* ① */ 락   ← 왜 둘 다 성공? /* ② */
tx1  UPDATE 같은 행 → /* ③ */ 락 필요 → tx2 때문에 대기
tx2  UPDATE 같은 행 → /* ③ */ 락 필요 → tx1 때문에 대기
→ /* ④ 네 조건 중 무엇이 성립했고, 고친 방법은 무엇을 깼나 */
```

### 3단계 — 처음부터

요구사항: 운영 로그에 `Deadlock found when trying to get lock` 이 찍혔다. **원인을 찾는 순서**를 5단계로 쓰고, 「고리의 반대편 문장이 로그에 없을 때」 할 일을 적어라.

---

## 단원 5. 트랜잭션 경계

### 1단계 — 이해

5-1. 「락은 커밋까지 안 놓는다」의 정식 이름은? 그래서 트랜잭션 길이가 왜 중요해지나?

5-2. 트랜잭션 안에서 AI·외부 API 를 부르면 안 되는 이유 두 가지(자원 관점, 결과 관점).

5-3. 알림을 저장하고 `@Async` 푸시가 안 읽은 개수를 세면 하나 모자랐다. 왜? 어떻게 고쳤나?

5-4. `REQUIRES_NEW` 를 부르면 바깥 트랜잭션은 어떻게 되나? 바깥이 쥔 락을 안쪽이 기다리면?

5-5. `@Async` 로 넘긴 작업은 바깥 트랜잭션에 참여하나? 이유는?

### 2단계 — 빈칸

트랜잭션이 있으면 커밋 뒤에, 없으면 바로 실행하는 헬퍼를 완성하라.

```java
private void afterCommit(Runnable task) {
    if (/* ① 지금 트랜잭션 동기화가 켜져 있나 */) {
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

### 3단계 — 처음부터

요구사항: 「가입 → 회원 저장 → AI 로 페르소나 생성(40초) → 저장 → 가입 축하 푸시」를 트랜잭션 경계를 그어 설계하라.
어디서 트랜잭션이 시작·끝나는지, AI 호출과 푸시는 어디에 두는지, 가입 보상 적립이 실패해도 가입은 살아야 한다는 조건까지.

---

## 단원 6. 인덱스와 실행 계획

### 1단계 — 이해

6-1. InnoDB 에서 「테이블 데이터」는 어디에 어떤 모양으로 저장되나?

6-2. 세컨더리 인덱스의 리프에는 무엇이 들어 있나? 세컨더리로 찾아 행 전체가 필요하면 몇 번 찾나? 그걸 한 번으로 줄이는 인덱스는?

6-3. 홈이 가끔 5초 넘게 멈췄던 원인과 처리를 「버퍼 풀」「페이지」라는 말을 써서 설명하라.

6-4. 복합 인덱스 `(round, rank)` 가 `rank` 까지 범위를 좁히려면 `round` 조건이 어떤 모양이어야 하나?

### 2단계 — 빈칸

아래 실행 계획 한 줄을 읽고 빈칸을 채워라.

```
EXPLAIN:  type=range  key=idx_user_id  used_key_parts=[user_id]  rows=5,720,910  filtered=100  Extra=Using where
```

- 접근 방식은 /* ① */ 이고, 고른 인덱스는 /* ② */ 다.
- 읽을 것으로 추정한 행은 약 /* ③ */ 행이다.
- `Using where` 는 /* ④ */ 라는 뜻이다.
- 복합 인덱스 `(round, rank)` 가 있는데도 이 계획이 나쁜 이유는 /* ⑤ */ 다.

### 3단계 — 처음부터

요구사항: 「느린 쿼리를 받았을 때」 확인 순서를 쓰라 — 무엇을 재고, `EXPLAIN` 에서 어느 칸을 보고, 어떤 순서로 고칠지(인덱스 추가 전에 먼저 볼 것 포함).
