# 설계

무엇을 왜 골랐나, 그리고 그 구조입니다.

| 문서 | 내용 |
|---|---|
| [설계 판단](./engineering-decisions.md) | 상황마다 무엇을 왜 골랐나 |
| [아키텍처·도메인 구조](./architecture.md) | 계층과 도메인 나눔 |
| [데이터 모델 (ERD)](./data-model.md) | 테이블과 관계 |
| [주요 흐름 (시퀀스)](./flows.md) | 결제 → 베리 적립, 가입 → 보상 지급 흐름 |
| [DB 동시성과 인덱스](./db-concurrency-and-index.md) | 개념, 밀도에 적용한 것, 남은 문제 |
| [예외와 트랜잭션](./exceptions-and-transactions.md) | 무엇이 커밋·롤백을 정하나, 예외는 어떻게 쓰나 |
| [베리(재화) 원장](./berry-ledger.md) | 인앱 재화의 적립·차감·회수 |
| [광고비 대시보드](./ad-spend.md) | 외부 API 연동과 일 배치 |
| [실시간 채팅·알림 (WebSocket·SSE)](./realtime-websocket.md) | 왜 HTTP 로는 안 되나, 주소·인증·커밋 뒤 전송·하트비트, 서버가 늘면 깨지는 것 |
