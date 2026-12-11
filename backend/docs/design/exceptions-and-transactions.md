# 예외와 트랜잭션 — 무엇이 커밋·롤백을 정하나, 예외는 어떻게 쓰나

예외는 두 가지를 동시에 정합니다. **트랜잭션의 운명**(커밋인가 롤백인가)과 **사용자가 받는 응답**(어떤 상태·코드인가).
1부는 앞의 것, 2부는 뒤의 것을 밀도의 실제 코드로 봅니다.

관련 사고: [pitfalls B-1](../pitfalls/B-persistence-context.md) — catch 하고 「계속 진행」했는데 전부 롤백 · [D-2](../pitfalls/D-concurrency.md) — 멱등은 제약으로

---

# 1부. 예외와 트랜잭션

## 1-1. 예외가 프록시를 지나가는 순간 결과가 정해진다

리포지토리(`save`·`saveAndFlush` 등)도 `@Transactional` 프록시입니다. 바깥 트랜잭션에 **참여(REQUIRED)** 한 프록시 안에서 런타임 예외가 나면,
그 프록시는 자기가 시작한 트랜잭션이 아니라 직접 롤백은 못 하고 **공유 트랜잭션에 「rollback-only」 도장을 찍은 뒤** 예외를 위로 넘깁니다.
catch 는 그 **뒤에** 실행됩니다.

```java
@Transactional
public TokenTransaction credit(...) {
    account.setPaidBalance(account.getPaidBalance() + amount);   // ① 잔액 +N (아직 메모리)
    try {
        return tokenTransactionRepository.saveAndFlush(tx);       // ② 중복 키 → 예외 → 도장
    } catch (DataIntegrityViolationException e) {
        ...                                                        // ③ 여기서 무엇을 하든 도장은 이미 찍혔다
    }
}
```

| ③ 에서 숨기면 (정상 반환) | ③ 에서 다시 던지면 (`throw new CustomException(...)`) |
|---|---|
| 바깥 프록시가 커밋하려다 도장을 보고 롤백 → **`UnexpectedRollbackException` → 500** | 바깥 프록시가 예외를 보고 롤백 → **의도한 에러 코드(409)** |
| DB 롤백, 호출자는 엉뚱한 예외, 원인 찾기 어려움 | DB 똑같이 롤백, 호출자는 정확한 사유 |

DB 결과는 같습니다. **숨겨 봐야 조용하지 않습니다.** 「중복이면 조용히 성공」을 원하면 예외가 나기 **전에** 처리합니다.

| 방법 | 원리 |
|---|---|
| 미리 조회 | INSERT 전에 「이미 있나」 확인 → 있으면 기존 것을 반환. 예외가 안 난다 (밀도 원장의 1차 방어) |
| `INSERT IGNORE` (네이티브) | 중복이면 예외 대신 0행 |
| 그 저장만 `REQUIRES_NEW` 로 분리 | 도장이 새 트랜잭션에만 찍힌다 (1-2, 단 묶음이 깨지지 않을 때만) |

## 1-2. 바깥(tx1)이 살아남는 건 한 경우뿐이다

| 안쪽(tx2) 전파 | 바깥에서 catch | tx2 | tx1 |
|---|---|---|---|
| REQUIRED | 안 함 | 롤백 | 롤백 |
| REQUIRED | 함 | 롤백 | **롤백** + `UnexpectedRollbackException` (B-1 사고) |
| REQUIRES_NEW | 안 함 | 롤백 | 예외가 올라와 롤백 |
| REQUIRES_NEW | **함** | 롤백 | ✅ **커밋** — 도장은 tx2 에만 찍히고 tx2 와 함께 사라진다 |

- tx2 는 **다른 빈**이어야 합니다. 같은 클래스에서 `this` 로 부르면 프록시를 안 거쳐 `REQUIRES_NEW` 가 꺼집니다(pitfalls C-1).
- 반대로 tx2 가 커밋된 뒤 tx1 이 실패해도 tx2 는 **남습니다** — 실패도 따로, 성공도 따로.
- tx2 는 커넥션이 달라 tx1 이 쥔 잠금을 기다립니다(pitfalls C-6).

그래서 기준은 「예외를 버티고 싶나」가 아니라 **두 작업이 한 묶음인가**입니다.

| 관계 | 쓰는 것 | 밀도 예 |
|---|---|---|
| 같이 성공·같이 실패해야 함 | REQUIRED, 예외는 **던짐** | 잔액 증가 + 원장 기록 — 기록만 실패하고 잔액이 커밋되면 「기록 없는 돈」 |
| 한쪽이 실패해도 다른 쪽은 남아야 함 | REQUIRES_NEW(다른 빈) + catch | 공지 읽음 + 조회수, 본 작업 + 활동 로그 |

## 1-3. 롤백은 기본적으로 unchecked 예외만이다

`@Transactional` 은 `RuntimeException`·`Error` 일 때만 롤백합니다. **checked 예외는 던져도 커밋됩니다.**

| | checked | unchecked |
|---|---|---|
| 상속 | `Exception` (RuntimeException 제외) | `RuntimeException` |
| 컴파일러 | `throws` 선언·catch 강제 | 강제 안 함 |
| `@Transactional` 기본 | **커밋** ⚠️ | 롤백 |
| 쓰는 자리 | 호출자가 **반드시 대응할 수 있는** 실패(파일 없음 등, 주로 라이브러리 경계) | 업무 실패·프로그래머 실수 — 대부분의 애플리케이션 예외 |

```java
public class MyException extends Exception { }      // checked
@Transactional
public void pay() throws MyException {
    account.minus(100);
    throw new MyException();      // 예외로 끝났는데 커밋 — rollbackFor = MyException.class 가 필요
}
```

Spring 이 checked 를 커밋으로 둔 이유는 EJB 관례를 따른 것입니다 — checked 는 「예상된 업무 결과」, unchecked 는 「복구 불가」로 봤습니다.
지금은 업무 예외도 unchecked 로 쓰는 게 보통이라, 실무에서는 **커스텀 예외를 RuntimeException 으로 만드는 것**으로 이 함정을 피합니다.
밀도는 `CustomException extends RuntimeException` 하나로 업무 예외를 통일해 `rollbackFor` 가 0곳입니다.

## 1-4. catch 는 버틸 실패만 정확히 골라 잡는다

| catch 범위 | 결과 |
|---|---|
| 그 예외를 정확히 | 의도대로 |
| 다른 타입(좁게 빗나감) | 예외가 빠져나가 롤백 |
| `catch (Exception e)`(너무 넓게) | 진짜 버그(NPE 등)까지 삼키고 **커밋** — 반쯤 된 데이터 |

- `Exception` 을 잡는 건 「무엇이 터져도 계속 가야 하는 곳」뿐입니다 — 커밋 뒤 푸시·소켓 전송.
- 밀도 TALK 입장은 `DataAccessException` 만 잡습니다 — 교착은 버티고(방은 연다), 버그는 드러냅니다.
- 넓은 타입을 잡았으면 코드로 다시 거릅니다.
  ```java
  } catch (CustomException e) {
      if (e.getErrorCode() != ErrorCode.PERSONA_ALREADY_EXISTS) throw e;   // 이것만 버틴다 (AuthService)
      ...
  }
  ```

---

# 2부. 예외를 어떻게 쓰나 — `ErrorCode` + `CustomException` + `GlobalExceptionHandler`

## 2-1. 예외는 셋으로 나눠 쓴다

| 종류 | 언제 | 응답 | 밀도 |
|---|---|---|---|
| **커스텀 예외 + 에러 코드** | 사용자에게 알릴 **업무 실패** | 그 코드의 4xx | `CustomException(ErrorCode.X)` |
| 자바 표준 예외 | 있을 수 없는 상태·프로그래머 실수 | 500 | `IllegalArgumentException`·`IllegalStateException` |
| Spring·프레임워크 예외 | DB·요청 형식 실패(Spring 이 감싼 것) | 핸들러가 골라 4xx 또는 500 | `DataIntegrityViolationException`·`MethodArgumentNotValidException` |

흐름은 한 방향입니다.

```
서비스: throw new CustomException(ErrorCode.USER_NOT_FOUND)
   ↓ (트랜잭션 롤백 — RuntimeException)
컨트롤러를 지나 밖으로
   ↓
GlobalExceptionHandler(@RestControllerAdvice): 예외 타입별 메서드가 받아 응답으로 바꿈
   ↓
HTTP 404 {"success": false, "message": "사용자를 찾을 수 없습니다", "code": "U001"}
```

서비스는 **「무엇이 실패했나」만** 말하고, 「몇 번 상태로, 어떤 모양으로 응답하나」는 핸들러 한 곳이 정합니다.

## 2-2. `ErrorCode` — 상태·코드·문구를 한 곳에

```java
@Getter @AllArgsConstructor
public enum ErrorCode {
    INVALID_INPUT_VALUE(HttpStatus.BAD_REQUEST, "C001", "잘못된 입력값입니다"),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "U001", "사용자를 찾을 수 없습니다"),
    DUPLICATE_CI(HttpStatus.CONFLICT, "U007", "이미 본인인증을 완료한 계정이 있습니다. 기존 계정으로 로그인해주세요"),
    PERSONA_ALREADY_EXISTS(HttpStatus.CONFLICT, "P002", "이미 페르소나가 존재합니다"),
    ...   // 약 150개
    private final HttpStatus httpStatus;
    private final String code;      // 도메인 접두사 + 번호: C(공통)·A(인증)·U(회원)·P(페르소나)·M(매칭)…
    private final String message;
}
```

- **앱은 문구가 아니라 `code` 로 분기합니다.** 문구는 바뀔 수 있고(맞춤법·안내 개선), 코드는 API 약속입니다. 코드를 바꾸면 이미 배포된 앱이 깨집니다(pitfalls F-1).
- **예외 클래스를 종류마다 만들지 않습니다.** `UserNotFoundException`·`DuplicateEmailException` … 을 150개 만드는 대신 클래스 하나 + enum 한 줄.
  새 실패가 생기면 enum 에 한 줄 추가로 끝나고, 앱 개발자에게 줄 에러 코드 목록이 한 파일에 모입니다.
- 상태 코드도 여기서 정해 서비스 코드에 `HttpStatus` 가 새지 않습니다.

## 2-3. `CustomException` — RuntimeException, 필요할 때만 덧붙이는 칸

```java
@Getter
public class CustomException extends RuntimeException {    // unchecked — 1-3
    private final ErrorCode errorCode;
    private final String reason;   // 같은 코드 안에서 무엇이 걸렸나 (예: 피드 연락처 금지 — 전화·링크·이메일이 한 코드)
    private final Object data;     // 응답 data 에 실을 추가 정보 (예: DUPLICATE_CI 의 기존 가입 방법·가린 이메일)

    public CustomException(ErrorCode errorCode) { super(errorCode.getMessage()); ... }
    public CustomException(ErrorCode errorCode, String message) { ... }            // 상황별 문구
    public static CustomException withData(ErrorCode errorCode, Object data) { ... }
}
```

- `reason`·`data` 는 **없으면 null 이고 응답에서 빠집니다**(NON_NULL). 그래서 이 칸을 쓰는 코드가 생겨도 다른 오류 응답의 모양은 그대로입니다 —
  응답 형태를 바꾸지 않고 정보만 더하는 방식(F-1).
- 하위 클래스는 「그 실패만 골라 잡을 곳이 여럿」일 때만 둡니다(예: `RetryableException extends CustomException`). 밀도는 아직 필요 없었습니다.

## 2-4. `GlobalExceptionHandler` — 예외 타입별로 응답을 정한다

`@RestControllerAdvice` 클래스 하나에 `@ExceptionHandler` 메서드를 타입별로 둡니다. Spring 은 **가장 구체적인 타입**의 메서드를 고릅니다.

| 받는 예외 | 응답 | 로그 | 설계 포인트 |
|---|---|---|---|
| `CustomException` | ErrorCode 의 상태 + code(+reason·data) | 4xx → **WARN**, 5xx → **ERROR** | 아래 ① |
| `MethodArgumentNotValidException`·`BindException` | 400, 첫 필드 오류 문구 | WARN | `@Valid` 검증 실패 |
| 경로 없음·메서드 불일치·형식 오류 | 404·405·400·415 | WARN | 클라이언트 잘못 — 장애가 아니다 |
| `OptimisticLockingFailureException` | 409 「처리 중입니다」 | WARN | 경합은 서버 결함이 아니다 |
| `DataIntegrityViolationException` | **중복 키만 409**, 나머지 500 | WARN / ERROR | 아래 ② ③ |
| `Exception` (최후) | 500 | ERROR + **클래스명** | 아래 ④ |

**① 4xx 는 WARN, 5xx 만 ERROR.** 처음엔 전부 ERROR 였고, 동성 프로필 열람 404 같은 「설계대로 거절한 것」이 오류 대시보드(Grafana)에 쌓였습니다.
ERROR 를 **실제 장애**로만 좁혀야 오류 수가 신호가 됩니다.

**② 중복 키만 409, 나머지 무결성 위반은 500.** 유니크 인덱스가 동시 요청을 **설계대로** 막은 것은 장애가 아닙니다. 그런데 이게 500 으로 나가자
더블탭한 사용자에게 「서버 오류」로 보였습니다(소개글 동시 게시 5회 → 1건 성공·4건 500, 돈은 정확했고 화면만 장애처럼 보임).
반면 FK 위반 같은 나머지까지 409 로 덮으면 **진짜 결함이 가려지므로** 원인 메시지(`Duplicate entry`)로 골라냅니다.

**③ `DuplicateKeyException` 으로 잡으면 안 된다 — 실제로 그랬다가 500 이 그대로 나갔다.** 그 하위 타입은 JDBC 변환기가 만드는 것이고,
JPA 는 플러시 실패를 상위 타입 `DataIntegrityViolationException` 으로만 넘깁니다. 「구체적으로 잡자」가 맞는 원칙이어도,
**프레임워크가 실제로 무슨 타입을 던지는지**를 확인해야 합니다.

**④ 최후 핸들러는 클래스명을 남긴다.** 메시지만으로는 어떤 예외인지 몰라 500 원인을 좁히는 데 왕복이 한 번 더 들었습니다.
5xx 는 오류 알림(`HttpStatusAlertFilter`)으로도 보냅니다.

## 2-5. 새 예외를 만들 때 체크리스트

- 사용자에게 알릴 실패인가? → `ErrorCode` 에 한 줄(상태·접두사 코드·문구) + `throw new CustomException(...)`
- 버그·있을 수 없는 상태인가? → 표준 예외(`IllegalStateException`), 500 으로 드러나게
- 앱이 기존 코드로 분기하고 있나? → **코드는 바꾸지 않는다.** 문구만 바꾸거나 새 코드를 추가
- 같은 트랜잭션 안에서 잡아 삼키지 않았나? (1-1) 삼켜야 하면 REQUIRES_NEW 로 분리할 수 있는 「따로」 작업인가? (1-2)
- checked 예외를 새로 만들지 않았나? (1-3)
- `catch (Exception e)` 를 쓰고 있다면 「무엇이 터져도 계속 가야 하는 곳」인가? (1-4)
