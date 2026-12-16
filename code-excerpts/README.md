# 코드 발췌

실서비스 프론트엔드에서 제가 설계·구현한 대표 코드입니다. 민감 정보(키·서버 주소·개인정보)는 제거하거나 placeholder(`api.example.com`, `<ONELINK_BASE>` 등)로 치환했습니다.
전체 빌드용이 아니라 **설계 판단을 읽기 위한 발췌**입니다.

| 파일 | 무엇을 보나 |
|---|---|
| `env.ts` | 하나의 코드베이스로 웹(도메인 자동 추종)+네이티브(빌드 값) 지원. 폴백은 항상 운영(fail-safe) |
| `validate-release-env.cjs` | 릴리즈 빌드에 로컬/사설 API_URL이 박히면 **빌드 자체를 실패**시키는 가드 |
| `signupFlow.ts` | 서버 응답 기반 가입 라우팅 + 계정 생성 전 상태 보존(pending) + deploy-order-safe |
| `apiClient.ts` | 401 자동 리프레시-재시도 인터셉터(갱신은 동시에 하나만 — single-flight) + `{success,data,message}` 통일 envelope |
| `analytics.ts` | 리퍼럴 deferred 딥링크 **이중 캡처**(AppsFlyer UDL + expo-linking 백업) |
| `RevenueReportTab.tsx` | 관리자 대시보드 — graceful degradation, 표시 반올림 vs 서버 정밀계산 분리 |
| `platformUtils.ts` | 크로스플랫폼 UX — OS 분기 다운로드 + 보안컨텍스트 클립보드 폴백 |
| `ReferralScreen.tsx` | 화면 컴포넌트 — 병렬 조회·상태 렌더 + 네이티브/웹 공유 분기 |
| `pushPermission.ts` | 푸시 권한 판정의 **플랫폼 차이 흡수**(안드로이드엔 `undetermined`가 없다) + 토큰 로테이션·멱등 구독 |
| `usePushPrimer.ts` | 프리퍼미션 — 팝업을 "설명한 화면" 뒤로 옮기고, 재노출 억제를 **모드별로** 분리 |
| `attendanceGuard.ts` | 일일 보상 호출 가드 — **클라이언트 시계를 판정에 쓰지 않는다**(서버 판정 날짜 + 어긋난 창 쓰로틀 + 서버 상태로 교정) |
| `otaLaunchUpdate.ts` | 무선 업데이트를 **켜는 그 실행에** 적용 — 상한 5초, 콜드 스타트 전용 |
| `appBadge.ts` | 앱 아이콘 배지 — 같은 호출의 **플랫폼별 부작용 차이**(Android 에서 배지 0 = 알림창 전체 삭제)를 사용자 행동 여부로 가른다 |
| `profileViewModalGate.ts` | 조회 알림 모달의 노출 조건 — 부작용 없는 조회 플래그·iOS 모달 중첩·탭 state 판정, 자동 노출은 볼 수 있는 사람만 |
| `splashGate.ts` | iOS 모달 중첩(스플래시 위 present 무시) — 화면마다 막지 않고 **「스플래시 끝남」 공용 신호 하나**로. 그리기만 늦추고 마운트·요청 수신은 유지 |
| `photoReveal.ts` | 사진 흐림 판정 — **서버가 정하고 앱은 따른다.** 판정 필드가 없으면 선명(배포 순서 무관), 공개 API 실패를 화면 동작으로 |
| `photoRevealStore.ts` | 「한 번 풀면 모든 화면에서 풀림」 전역 저장소 — 공개만 알리고 잠금은 알리지 않아 화면끼리 다시 그리기 루프 차단, 판정이 원래 안 실리는 경로는 「모르면 흐림」 |
| `signupNextStep.ts` | 가입 마지막 구간의 「다음 화면」 규칙 — 비동기 분석 완료가 언제 오든 **같은 입력이면 같은 화면**, 사진 고르는 사람을 끌고 가지 않는다 |
| `aiDate.ts` | 페르소나 소개팅 — 조회 응답 하나로 버튼 5가지, 오류 코드별 결과, 모르는 상태값은 진행 중으로 보지 않기, 알림 진입 시 같은 화면 중복 방지 |
| `acquaintanceBlock.ts` | 지인 차단 — 연락처를 **기기에서** 휴대폰 번호·성 한 글자로 줄여 보내는 규칙(번호 정규화, 중복 제거, 5,000개 한도, 500개 묶음, 오류 코드 → 문구) |
| `reanalyzeAsync.ts` | 페르소나 재분석 비동기 — 접수 응답 판정, 폴링 한 번의 결과, 앱 복귀 때 할 일(이 기기 접수 기록·마지막 안내 버전 기준으로 한 번만) |
| `withdrawReason.ts` | 탈퇴 사유 코드 8개 — 「기타」만 입력 필수, 옛 서버·옛 집계 호환 필드를 함께 보냄 |
| `modalGap.ts` | iOS 모달 간격 — 닫히는 중인 Modal 위의 새 Modal을 iOS가 무시하는 문제, iOS에서만 기다린다 |
| `chatSendConfirm.ts` | 1:1 채팅 전송 확인 — 전송 번호로 에코와 말풍선 짝짓기(보내는 중 → 보냄/실패), 늦은 에코·재전송 중복 없음, 옛 서버 폴백, 목록 재조회 때 확정 안 된 말풍선 유지 |

`analytics.ts`의 리퍼럴 경로와 `ReferralScreen.tsx`는 2026-11 친구 초대 기능을 앱에서 제거하면서 실서비스에서는 빠졌습니다. 설계 기록으로 남겨 둡니다.

설계 배경은 [`../docs`](../docs)의 문서에 정리돼 있습니다.
