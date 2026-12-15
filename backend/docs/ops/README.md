# 운영·장애

운영 중 난 문제를 어떻게 규명하고 고쳤나, 그리고 운영 기반입니다.

| 문서 | 내용 |
|---|---|
| [실운영 트러블슈팅](./troubleshooting.md) | 장애마다 증상 → 원인 규명 → 수정 |
| [서버가 N대가 되면](./scale-out-readiness.md) | 「한 대」를 전제로 한 곳 전수 점검 |
| [공용 DB 이웃 서비스의 DELETE](./shared-db-neighbor-query.md) | 요구사항을 그대로 옮긴 WHERE 와 옵티마이저의 비용 오판 |
| [풀 밖 백필 프로그램의 끊김](./standalone-batch-stale-connection.md) | 준비한 문장을 쥔 채 쉬면 세션이 죽는다 |
| [RDS 블루/그린 업그레이드](./rds-bluegreen-upgrade.md) | MySQL 8.0 → 8.4, 다운타임 약 1분 |
| [모니터링 인프라](./monitoring-infra.md) | 사무실 PC 한 대를 모니터링 서버로 |
| [알림 중계](./alert-relay.md) | 운영 서버가 아니라 모니터링 PC 에서 보내는 장애 알림 메일 |
