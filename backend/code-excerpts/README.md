# 코드 발췌

실서비스에서 제가 설계·구현을 주도한 대표 코드입니다. 민감 정보(키·DB·개인정보·스토어 식별자)는 포함돼 있지 않습니다.
전체 빌드용이 아니라 **설계 판단을 읽기 위한 발췌**입니다.

## 재화(베리) — 원장·결제·동시성

| 파일 | 무엇을 보나 |
|---|---|
| `TokenLedgerService.java` | 인앱 재화 원장 — 유상/무상 적립, FIFO 만료 로트, 혼합 차감, 멱등 |
| `TokenAccount.java` | 잔액 계정 — 동시 갱신은 **비관적 락(`FOR UPDATE`)**, `@Version` 은 락 밖 경로를 잡는 안전망, 사용자당 1행 유니크 |
| `ChargeReceiptVerifier.java` | 결제 검증 **디스패처** — platform으로 플랫폼별 검증기에 위임(격리) |
| `AppleChargeReceiptVerifier.java` | Apple **StoreKit2 JWS 오프라인 서명검증** (x5c 체인 → Apple Root CA, 샌드박스/운영 라우팅) |
| `TokenChargeService.java` | 충전 검증→적립 오케스트레이션 + **환불 회수(clawback)** — 이미 소진 시 잔액이 음수(빚)가 될 수 있음 |
| `TokenRewardEventListener.java` | 가입 커밋 후 별도 트랜잭션 보상 + **CI 해시 멱등키**(재가입 파밍 차단) |
| `CiHasher.java` | 사람 단위 멱등키를 위한 CI 해시 (개인정보 미저장) |

## 도메인 로직

| 파일 | 무엇을 보나 |
|---|---|
| `NiceIdentityGuard.java` | NICE 본인인증 **1인 1계정** 가드 (CI 유니크 + 살아있는 계정 중복 거부 / 탈퇴 계정 승계) |
| `ReferralService.java` | 친구 초대 — 3중 어뷰징 방지, 가입과 분리된 처리 (2026-11 실사용 0건으로 기능을 끔 — 끄는 방식은 결정 §31) |
| `ExploreCandidateFilter.java` | 탐색 후보 필터 — 스킵/신고(양방향 차단)/기매칭/요청중 제외 |
| `AcquaintanceMatch.java` | 지인 차단 — 번호를 **한 형식으로 맞춘 뒤 HMAC 대조값**으로 비교(가입 경로마다 다른 암호문 문제), 내가 등록한 번호·내 번호를 등록한 사람 **양방향** 판정, 묶음 등록은 `INSERT IGNORE`(rollback-only 회피), 회원 여부 비노출 |
| `AgeGapFill.java` | 나이 차 필터 — ±5살, 10명 미만이면 **나이가 가까운 순으로 ±10까지만** 채움, 모르면 남김, 휴면 채움보다 먼저 |
| `ExploreCandidatePool.java` | 홈·탐색 후보 공용 묶음 — **보는 사람과 무관한 것(후보 전원·성격·방문일)만** 성별별 공유, **교체는 1분마다 스케줄러가·요청은 읽기만**(만료 순간 사용자가 적재를 떠안던 5~50초 멈춤 제거, 실패 시 직전 묶음, 가상 스레드라 `ReentrantLock`), 보는 사람별 필터는 매 요청, 자정 넘으면 즉시 버림, 시간·날짜를 주입받아 만료를 테스트 |
| `MbtiCompatibilityUtil.java` | 페르소나/MBTI 궁합 점수 계산 — 매칭·추천의 도메인 규칙 |
| `FeedComment.java` | 커뮤니티 댓글 엔티티 — 2단계 고정, **상태 보존(soft delete)**, 카운터 컬럼 대신 원본 집계 |
| `AttendanceStreakService.java` | 연속 출석 — **매번 세는 방식이 상한에서 얼어붙던 것**을 상태 저장으로 전환, `% 7`을 저장하지 않는 이유 |
| `HomeThemeSelection.java` | 추천 후보 선발 — 결정적 정렬이 만든 「매일 같은 사람」, 일일 셔플·반복 노출 방지·희소 테마 우선 배정 |
| `ExploreSortPolicy.java` | 추천 줄 세우기 — **제외 대신 후순위, 정확값 대신 버킷, 회전을 살리는 비교자 순서**(나이 티어 → 30일 활성 → 마지막 노출일 → 사진 → 접속 버킷 → 시드 셔플), XOR 해시가 날짜를 못 섞던 문제와 splitmix64 확산 |
| `SignupTransactionBoundary.java` | 회원가입 — **트랜잭션 경계에서 외부 호출 분리**. 자기호출 프록시 함정과 `TransactionTemplate` 선택 이유, 251줄 메서드 추출, 커넥션 점유 22.5초→0초 실측 |

## 알림 · AI 채점

| 파일 | 무엇을 보나 |
|---|---|
| `PushService.java` | 푸시 카테고리 필터 — 판정을 발사 지점이 아니라 **토큰 조회 쿼리**에 집중, 야간 광고 차단(법령), 미발송도 기록. **앱 아이콘 배지** — 토큰별 안 읽은 개수(알림함과 같은 함수), 같은 숫자끼리 멀티캐스트 묶기, 계산 실패 시 배지 없이 발송 |
| `NotificationDispatch.java` | 알림 저장 → 푸시를 **커밋 뒤로(`afterCommit`)** — `@Async` 스레드가 커밋 전 행을 못 봐 배지가 1 모자라던 문제, 롤백 시 푸시 미발송, AFTER_COMMIT 리스너 안에서 등록한 후처리가 안 도는 함정 |
| `AffinityScoring.java` | LLM 대화 채점 — 구조화 출력/마커 이중 경로, 깨진 마커 방어(실측 기반), EMA 누적 |
| `NoticeViewCount.java` | 공지 읽음 + 조회수 — `REQUIRES_NEW` 가 **바깥 트랜잭션의 FK 공유 잠금**을 기다려 50초 멈추던 것을 `afterCommit` 으로 미룸. DB 교착 탐지가 못 잡는 이유 |
| `AiConcurrencyLimiter.java` | AI 호출 동시 상한 — 가상 스레드엔 풀이 없어 **보호할 자원(공급사) 앞에 공정 세마포어**(벌크헤드), 자리는 요청 한 번마다·반납은 `finally`, 대기 초과는 재시도 안 함, 0 = 끔. 함께: **응답 대기 초과는 재시도하지 않고 연결 단계 실패만 재시도**하는 원인 사슬 판별 |
| `ReportNickname.java` | AI 리포트 호칭 — 문장엔 **`{닉네임}` 자리표시**만 저장, 응답 조립 때 현재 닉네임으로 채움(중첩 맵 사본, 빈 닉네임은 다른 개인정보로 대신하지 않음) |
| `AiDateScore.java` | 페르소나 소개팅 궁합 점수 — **AI 자기 채점이 80~99 로 몰려** 점수를 두 페르소나 4축 차이로 코드가 냄(차이 ×2 로 벌림, 경계값은 300×300 쌍 실측), AI 에겐 숫자 없이 축별 방향만 |
| `AiDateCompletion.java` | AI 생성(수십 초)은 트랜잭션 밖, **차감+저장 한 트랜잭션 · 실패 기록은 밖에서 `REQUIRES_NEW`**(rollback-only 함정), 결과 뒤 과금·실패 미차감, 기다리는 사이 차단되면 조용히 종료, 끝나지 못한 건 10분 뒤 실패 처리 |

## 외부 연동

| 파일 | 무엇을 보나 |
|---|---|
| `GoogleAdsClient.java` | 광고 API 연동 (OAuth 토큰 교환 + GAQL, SDK 없이 REST) |
| `ClaudeClient.java` | AI 멀티 프로바이더 — Claude 5 세대 대응(temperature/thinking), JSON 파싱 방어 |
| `AppsFlyerIdService.java` | 광고 가입 전환 누락 보완 — 식별자가 가입 완료 뒤에야 들어오면 그때 한 번 전송. 「처음 채움」을 **조건부 UPDATE 의 영향 행 수**로 판정(별도 플래그 없이 동시 요청에도 회원당 1회), 7일 기한 |
| `RegistrationConversionOnce.java` | 위 전제가 깨진 후속 — 다른 요청의 **전 칼럼 UPDATE 가 식별자를 null 로 되돌려** 전환이 반복됨. `@DynamicUpdate` + 전용 칼럼을 조건부 UPDATE 로 **차지한 요청만 발송**, 배포 전 기존 발송분 백필 |

## 운영·모니터링

| 파일 | 무엇을 보나 |
|---|---|
| `ManagementPortSecurity.java` | 모니터링 지표 엔드포인트 — **관리 포트를 127.0.0.1 로 분리**하고, 보안 규칙을 경로가 아니라 **요청이 들어온 포트**로 갈라 설정이 빠지면 닫힌 쪽으로 실패하게 |
| `SchedulingConfig.java` | `@Scheduled` 스케줄러를 **이름(`taskScheduler`)으로 명시** — 기본값이 사실상 한 줄이라 25개 작업이 스레드 하나에 줄 서던 것, 가상 스레드 스케줄러도 `fixedDelay` 는 한 스레드라 플랫폼 스레드 풀(8)을 고른 이유(노트 C-7) |
| `AsyncConfig.java` | `@Async` 실행기를 **이름(`taskExecutor`)으로 명시한 가상 스레드 실행기** — 실행기 빈이 여럿이라 호출마다 새 플랫폼 스레드(상한 없음)로 떨어지던 것, 같은 원인인데 `@Scheduled` 와 반대로 가상 스레드를 고른 이유, pinning 확인(노트 C-8) |
| `monitoring/config.alloy` | 운영 서버 수집기 설정 — 로그 멀티라인 묶음·레벨 라벨, 서버 자원, Spring 지표를 사설망으로 **push** |

---

설계 배경은 [`../docs`](../docs)의 문서에 정리돼 있습니다.

### 읽는 순서 추천
1. `TokenLedgerService` + `TokenAccount` — 원장 패턴과 동시성
2. `AppleChargeReceiptVerifier` — 돈을 다루는 검증 로직(오프라인 JWS)
3. `TokenRewardEventListener` + `CiHasher` — "사람 단위 멱등"이라는 판단
4. `ReferralService` — 위 멱등 개념을 어뷰징 방지에 응용

---

열람용으로 공개한 자료입니다. 문서·코드·이미지의 무단 복제·배포·상업적 이용을 금합니다.
