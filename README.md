# mildo

| 프로젝트 | 한 줄 | 입구 |
|---|---|---|
| **mildo 백엔드** | AI 페르소나 기반 소개팅·매칭 실서비스의 백엔드를 1인으로 0→1 설계·구현·운영. 결제·재화 원장, 동시성·트랜잭션, AI 연동, 운영 모니터링 | [`backend/`](./backend/README.md) |
| **AI 에이전트 개발 파이프라인** | 같은 서비스의 개발·검증을 AI 에이전트로 돌린 구축기. 이슈 → 구현 → 검증 → 사람 승인, 권한으로 막는 안전 설계, 관제 화면 | [`agent/`](./agent/README.md) |

## 백엔드에서 먼저 볼 곳

- [설계 판단](./backend/docs/design/engineering-decisions.md) — 무엇을 왜 골랐나
- [트러블슈팅](./backend/docs/ops/troubleshooting.md) — 운영 장애를 어떻게 규명했나
- [기술 노트](./backend/docs/pitfalls/README.md) — 정상 동작이 겹칠 때 무엇이 깨지나, 그리고 [코드 리뷰 체크리스트](./backend/docs/pitfalls/review-checklist.md)
- [DB 동시성과 인덱스](./backend/docs/design/db-concurrency-and-index.md)

---

열람용으로 공개한 자료입니다. 문서·코드·이미지의 무단 복제·배포·상업적 이용을 금합니다.
