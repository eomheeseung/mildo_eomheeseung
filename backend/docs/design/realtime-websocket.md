# 실시간 채팅·알림 — WebSocket · STOMP · SSE

밀도의 1:1 채팅과 공개 채팅(밀도 TALK)은 WebSocket 위에 STOMP 를 얹어 돌리고, 웹의 실시간 알림은 SSE 로 보냅니다(네이티브 앱은 FCM 푸시). 여기서 실제로 깨졌던 것들은 [노트 H 장](../pitfalls/H-realtime.md) 에 따로 모았습니다. 이 문서는 **왜 HTTP 로는 안 되는지**부터, 연결·인증·보내기·끊김 감지, 서버가 여러 대가 되면 무엇이 깨지는지까지 밀도 코드로 설명합니다.

## 한 줄씩 먼저

- **HTTP 는 요청해야 답이 온다.** 상대가 보낸 메시지를 서버가 먼저 밀어 줘야 하는 채팅에는 계속 열린 통로가 필요하다.
- **WebSocket 은 통로, STOMP 는 그 안의 말투**다. 통로만 있으면 「어느 방 이야기인지」를 직접 정해야 하는데, STOMP 가 주소(destination)·구독·전송 규칙을 준다.
- **인증은 연결할 때 한 번**(STOMP `CONNECT` 의 JWT), **방 권한은 구독·전송마다** 본다.
- **보내기는 커밋 뒤에.** 트랜잭션 안에서 쏘면 롤백돼도 화면에는 남는다.
- **하트비트를 켜야 조용한 방이 살아 있다.** 안 켜면 nginx 가 5분 뒤 자르고, 끊긴 사람을 몇 분씩 못 알아챈다.
- **지금 브로커는 서버 메모리 안에 있다.** 서버가 두 대가 되면 다른 서버에 붙은 사람에게 메시지가 안 간다.

## 1. 왜 HTTP 로는 안 되나

| 방식 | 어떻게 | 밀도에서 |
|---|---|---|
| 짧은 폴링 | 앱이 몇 초마다 「새 거 있어?」를 묻는다 | 대부분 빈 답이라 낭비. 채팅에는 늦다 |
| SSE | 클라이언트가 연결을 열어 두고 **서버만** 계속 보낸다(한 방향) | **웹 알림**에 쓴다 — 서버가 알려 주기만 하면 된다. 네이티브 앱은 SSE 대신 FCM 푸시 + 앱이 켜져 있을 때 15초 조회 |
| WebSocket | 한 번 연결하면 **양쪽이 아무 때나** 보낸다 | **채팅**에 쓴다 — 보내기도 받기도 잦다 |

알림(SSE)과 채팅(WebSocket)을 나눈 기준은 「앱도 자주 보내는가」입니다. 알림은 서버가 보내기만 하므로 단순한 SSE 로 충분하고, 채팅은 양쪽이 계속 주고받으므로 WebSocket 을 씁니다.

## 2. 층으로 보면

```
TCP               연결 (3-way handshake)
 └ HTTP           처음 한 번: "Upgrade: websocket" 요청 → 101 Switching Protocols
    └ WebSocket   그 뒤로는 HTTP 가 아니라 프레임을 양쪽에서 주고받는 통로
       └ STOMP    프레임 안의 말투: CONNECT · SUBSCRIBE · SEND · MESSAGE · DISCONNECT
```

이메일에 비유하면 TCP 위에 SMTP 라는 「메일 보내는 규칙」이 있듯, WebSocket 이라는 통로 위에 STOMP 라는 「메시지 주고받는 규칙」이 있습니다. **STOMP 는 필수가 아니라 선택**입니다. 안 쓰면 「이 메시지는 몇 번 방 것이고 누구에게 보내라」를 직접 만들어야 하는데, STOMP 를 쓰면 Spring 이 주소로 나눠 주고 구독자에게 뿌려 줍니다.

SockJS 는 WebSocket 이 막힌 환경(오래된 프록시 등)에서 HTTP 로 흉내 내는 대체 경로입니다. 밀도는 엔드포인트에 `withSockJS()` 를 켜 두었습니다. SockJS 는 자체 하트비트도 있어서, 서버가 25초 동안 조용하면 `h` 한 글자를 보냅니다(서버 → 앱 한 방향).

**STOMP 에는 포트 번호가 따로 없습니다.** SMTP 는 TCP 위에서 혼자 도는 규약이라 전용 포트(25·587)가 있지만, 밀도의 STOMP 는 WebSocket **안에서** 오가는 말투라 WebSocket 이 쓰는 HTTPS 443 과 주소(`/ws-chat`)를 그대로 씁니다. (STOMP 를 TCP 에 바로 올리는 경우도 있어서, RabbitMQ 같은 브로커에 붙을 때는 61613 포트를 흔히 씁니다.)

## 2-1. STOMP 프레임 — 실제로 오가는 글자

STOMP 는 글자로 된 단순한 형식입니다. 한 덩어리(프레임)는 **명령 → 헤더(이름:값, 한 줄에 하나) → 빈 줄 → 본문 → NULL 문자** 순서입니다.

```
SEND                                  ← 명령
destination:/app/talk/7/send          ← 헤더
content-type:application/json
                                      ← 빈 줄 = 헤더 끝
{"content":"안녕하세요","clientMsgId":"a1b2"}^@     ← 본문, 끝은 NULL(^@)
```

**STOMP 가 정하는 건 겉모양뿐**입니다. 본문에 무엇을 넣을지는 정하지 않고, `content-type` 헤더로 형식만 알립니다. 밀도는 본문을 JSON 으로 쓰고, **본문의 모양은 서버 DTO 가 계약**입니다. Spring 이 `content-type` 을 보고 Jackson 으로 본문을 DTO 로 바꿔 `@Payload` 에 넣어 주고, 보낼 때는 DTO 를 JSON 으로 바꿉니다. 앱이 DTO 에 없는 필드를 보내도 Jackson 이 무시해서 오류가 나지 않습니다 — 「필드 추가는 자유」가 소켓 본문에도 그대로입니다.

**명령은 몇 개 안 됩니다.**

| 보내는 쪽 | 명령 | 밀도에서는 |
|---|---|---|
| 앱 | `CONNECT` | 연결 시작. `Authorization` 헤더에 로그인 때 받은 JWT, `heart-beat` 헤더에 원하는 주기 |
| 앱 | `SUBSCRIBE` / `UNSUBSCRIBE` | 이 주소를 듣겠다 / 그만 듣겠다 |
| 앱 | `SEND` | `/app/...` 로 보낸다 → `@MessageMapping` 메서드로 간다 |
| 앱 | `DISCONNECT` | 연결 끝 |
| 서버 | `CONNECTED` | **Spring 이 자동으로 만든다** — 우리 코드에 없다 |
| 서버 | `MESSAGE` | **우리가 만드는 유일한 것** — `messagingTemplate.convertAndSend(...)` |
| 서버 | `ERROR` | 우리가 직접 보내는 곳은 없다. `CONNECT` 인증 실패 때 Spring 이 보내고 연결을 끊는다 |
| 서버 | `RECEIPT` | 쓰지 않는다. 앱이 `receipt` 헤더를 붙일 때만 오는 「받았다」 확인 |

### CONNECTED 는 어떻게 만들어지나

```
앱의 CONNECT 글자
 → ① StompSubProtocolHandler 가 글자를 프레임으로 해석
 → ② 우리 인터셉터(WebSocketAuthInterceptor) — JWT 검증, 통과하면 principal 에 회원 id 를 심는다
      └ 예외를 던지면 ①이 잡아 ERROR 를 보내고 연결을 끊는다
 → ③ 메모리 브로커가 세션을 명단에 올리고 하트비트 값을 정해 「연결 수락」을 만든다
 → ④ ①이 그것을 CONNECTED 글자로 바꿔 보낸다
      CONNECTED
      version:1.2
      heart-beat:10000,10000     ← 브로커에 설정한 값
      user-name:1234             ← ②에서 심은 회원 id
```

Spring 의 판단 기준은 **「`CONNECT` 가 인터셉터를 예외 없이 통과했는가」** 하나입니다. 우리 코드는 통과시킬지만 정합니다.

### MESSAGE — 방 전체에게, 한 사람에게

```java
messagingTemplate.convertAndSend("/topic/talk/" + roomId, message);                 // 방 구독자 전원
messagingTemplate.convertAndSendToUser(userId.toString(), "/queue/talk-error", err); // 그 사람만
```

브로커가 구독한 연결마다 `MESSAGE` 프레임을 만듭니다. 헤더의 `subscription` 은 앱이 구독할 때 붙인 번호라 앱이 어느 콜백으로 넘길지 알고, `message-id` 는 브로커가 붙인 프레임 번호입니다(우리 메시지 번호 `messageId` 와는 다른 것). `convertAndSendToUser` 는 주소를 그 사람 세션 전용으로 바꿔 주므로, 앱은 `/user/queue/talk-error` 를 구독하고 남의 오류는 받지 않습니다.

### 업무 오류는 ERROR 로 보내지 않는다

STOMP `ERROR` 는 **보내는 순간 연결이 끊기는 신호**입니다. 금칙어 하나 때문에 채팅 연결 전체가 끊기면 안 되므로 오류를 셋으로 나눴습니다.

| 상황 | 보내는 것 | 연결 |
|---|---|---|
| 토큰이 없거나 틀림(`CONNECT`) | `ERROR` (Spring 자동) | 끊김 — 맞는 처리 |
| 남의 방 구독·전송 | 아무것도 — 인터셉터가 `null` 을 돌려 그 프레임만 버린다 | 유지 |
| 금칙어·도배·닫힌 방 | 평범한 `MESSAGE` 를 `/user/queue/talk-error`·`/user/queue/chat-error` 로 | 유지 |

「받았다」 확인도 `RECEIPT` 대신 **서버 에코**로 합니다. 저장된 메시지가 방 전체에 돌아올 때 `clientMsgId` 로 내 것인지 알아봅니다. 참고로 `/queue/chat-read-receipt` 는 이름만 비슷할 뿐 「상대가 읽었다」를 알리는 우리 기능의 주소이고, STOMP `RECEIPT` 와 관계가 없습니다.

## 3. 밀도의 주소 체계

```java
// WebSocketConfig
config.enableSimpleBroker("/queue", "/topic")        // 서버가 내보내는 주소 — 메모리 브로커가 구독자에게 뿌린다
      .setHeartbeatValue(new long[]{10_000, 10_000})
      .setTaskScheduler(webSocketHeartbeatScheduler());
config.setApplicationDestinationPrefixes("/app");    // 앱이 보내는 주소 — @MessageMapping 메서드로 간다
config.setUserDestinationPrefix("/user");           // 특정 사람에게만
registry.addEndpoint("/ws-chat").setAllowedOriginPatterns(...).withSockJS();
```

| 주소 | 방향 | 쓰임 |
|---|---|---|
| `/app/talk/{roomId}/send` | 앱 → 서버 | 밀도 TALK 발화. `TalkWebSocketController.send` 로 간다 |
| `/topic/talk/{roomId}` | 서버 → 방 전원 | 발화 브로드캐스트. **한 번 보내면** 구독자 전원에게 간다 |
| `/topic/talk/{roomId}/events` | 서버 → 방 전원 | 입장 같은 방 이벤트. 발화 토픽과 나눴다 |
| `/user/queue/talk-error` | 서버 → 보낸 사람만 | 금칙어·도배·발언 금지로 실패한 이유 |
| `/app/chat/{roomId}/send` | 앱 → 서버 | 1:1 메시지 |
| `/user/queue/chat/{roomId}` | 서버 → 그 사람만 | 1:1 메시지. 두 사람에게 **각각** 보낸다 |
| `/user/queue/chat-list-update` · `chat-read-receipt` · `chat-error` | 서버 → 그 사람만 | 목록 갱신·읽음·전송 실패 |

**`/topic` 과 `/user/queue` 를 고른 기준**은 「받는 사람이 정해져 있나」입니다. 공개방은 지금 방을 보고 있는 누구에게나 같은 것을 보내므로 공유 토픽 하나에 한 번 보냅니다. 1:1 은 두 사람만 받아야 하므로 사람마다 개인 주소로 보냅니다. `/user/queue/...` 는 Spring 이 접속자별 주소로 바꿔 주므로 남의 개인 주소를 구독해도 받지 못합니다.

**이벤트 토픽을 따로 판 이유.** 이미 배포된 앱은 `/topic/talk/{roomId}` 로 오는 것을 전부 말풍선으로 그립니다. 거기에 입장 알림 같은 다른 모양을 흘리면 옛 앱이 그것까지 말풍선으로 그리거나 파싱에서 터집니다. 새 토픽을 파면 구독하지 않는 옛 앱은 아무 영향이 없습니다([노트 F-1](../pitfalls/F-compatibility.md) — 응답 모양을 바꾸면 깔린 앱이 깨진다).

## 4. 인증 — 연결할 때 한 번, 방 권한은 매번

HTTP 요청은 필터가 매번 JWT 를 봅니다. WebSocket 은 연결이 한 번 열리면 그 뒤로 HTTP 요청이 없으니, **어디서 누구인지를 정하느냐**가 문제입니다.

```
HTTP 필터     /ws-chat/** 는 통과 (permitAll) — 연결을 여는 단계에서는 막지 않는다
STOMP CONNECT  Authorization: Bearer <JWT> 헤더를 검증 → 사용자 id 를 세션의 principal 로 심는다
SUBSCRIBE·SEND 주소가 TALK 방이면 그 방에 들어갈 수 있는 사람인지 매번 본다
```

```java
// WebSocketAuthInterceptor.preSend — 앱이 보내는 모든 STOMP 프레임이 지나간다
if (SUBSCRIBE 또는 SEND && 주소가 TALK 방) {
    if (!talkRoomAccessPolicy.canAccess(userId, roomId)) return null;   // 프레임을 버린다. 연결은 유지
}
if (CONNECT) {
    JWT 검증 → accessor.setUser(new UsernamePasswordAuthenticationToken(userId, ...));
}
```

- **왜 연결 단계(HTTP)에서 안 막나.** 브라우저 WebSocket 과 SockJS 는 연결 요청에 `Authorization` 헤더를 마음대로 붙일 수 없습니다. 그래서 연결은 열어 주고, 그 안의 첫 STOMP 프레임(`CONNECT`)에 토큰을 실어 검증합니다. 토큰이 없거나 틀리면 예외를 던져 연결을 끊습니다.
- **principal 이름이 사용자 id** 라서, 컨트롤러는 `Long.parseLong(principal.getName())` 으로 보낸 사람을 압니다. 앱이 보낸 「나는 몇 번이다」를 믿지 않습니다.
- **방 권한은 매 프레임 본다.** 앱 화면이 방을 골라 주더라도, 앱을 거치지 않고 `/topic/talk/2` 를 직접 구독하면 여기서 막힙니다. 막을 때 오류 프레임도 주지 않습니다. 남의 방은 있는지 없는지조차 알려 주지 않으려는 것입니다.
- **공유 토픽 구독은 허용 목록만.** `/topic/talk/{id}`, `/topic/talk/{id}/events` 외의 `/topic` 구독은 버립니다. 새 공유 주소는 기본으로 닫히고 목록에 넣어야 열립니다([노트 H-2](../pitfalls/H-realtime.md)).
- **인터셉터는 빈이고, 설정이 주입받아 들어오는 통로에 등록합니다**(`configureClientInboundChannel` → `registration.interceptors(...)`). 빈이어야 JWT 검사기·회원 저장소·방 판정을 주입받을 수 있습니다. 들어오는 통로에만 걸리므로 서버가 `convertAndSend` 로 내보내는 메시지는 이 인터셉터를 지나지 않습니다.
- **인터셉터는 메시징 빈을 주입받지 않습니다.** 브로커와 `SimpMessagingTemplate` 을 만드는 쪽이 바로 이 설정이라, 인터셉터가 그것을 물면 설정과 인터셉터가 서로가 먼저 만들어지길 기다리는 빈 순환이 생깁니다. 그래서 방 판정(`TalkRoomAccessPolicy`)도 메시징 빈 없이 짜 두었습니다. 하트비트 스케줄러를 따로 만든 것도 같은 이유입니다(§7).

## 5. 보내는 흐름

**밀도 TALK (공개방)**

```
SEND /app/talk/7/send
 → 도배 판정 (DB 안 씀 — 제일 먼저)        걸리면 /user/queue/talk-error, 끝
 → 금칙어                                  걸리면 저장도 에코도 없음, 보낸 사람에게만 이유
 → 저장 (발언 금지·방·중복 확인과 한 트랜잭션)
 → 커밋 뒤 /topic/talk/7 로 한 번 브로드캐스트  ← 보낸 사람도 받는다
 → @태그 푸시
```

- **보낸 사람도 자기 메시지를 받는 게 의도**입니다. 앱이 먼저 말풍선을 그리지 않고(낙관적 표시 안 함) **서버 에코를 기다려** 그립니다. 그래서 금칙어로 막힌 발화는 에코가 없으니 화면에 아예 안 뜹니다. 「안 보낸다」 한 가지로 저장 거절과 화면 거절이 같이 끝납니다.
- **실패는 보낸 사람에게만.** 공개방 토픽에 뿌리면 남의 실패까지 모두에게 보입니다.
- **한 사람의 실패가 연결을 끊지 않게** 컨트롤러 전체를 잡아 로그만 남깁니다.

**1:1 채팅**

```
SEND /app/chat/12/send
 → 저장                                   실패하면 /user/queue/chat-error (보낸 사람만)
 → 두 사람에게 각각 /user/queue/chat/12
 → 두 사람의 목록 갱신 (사람마다 안 읽은 수가 달라 각자 만든다)
 → 받는 사람에게 FCM 푸시 (앱이 꺼져 있어도 알게)
```

1:1 은 앱이 말풍선을 먼저 그려 두는 방식이라 **저장이 실패하면 반드시 알려야** 합니다. 안 알리면 상대에게 안 간 메시지가 보낸 것처럼 남습니다. 반대로 저장 뒤 브로드캐스트·푸시가 실패하면 알리지 않습니다. 메시지는 이미 저장돼 다시 들어오면 보이므로, 「못 보냈다」고 하면 같은 메시지를 또 보내게 됩니다.

## 6. 커밋 뒤에 보낸다

소켓으로 나간 신호는 되돌릴 수 없습니다. 트랜잭션 안에서 보내고 뒤에서 롤백되면 **DB 에는 없는 메시지가 남의 화면에 남습니다.**

- 발화·1:1 메시지는 **저장 메서드(트랜잭션)가 끝난 뒤** 컨트롤러에서 보냅니다.
- 입장 알림처럼 트랜잭션 **안에서** 생기는 신호는 `afterCommit` 에 예약해 커밋된 뒤에만 나가게 했습니다.

자세한 경위와 리스너 방식과의 비교는 [노트 C-3](../pitfalls/C-transaction-boundary.md) 에 있습니다.

## 7. 하트비트 — 서로가 살아 있는지 확인한다

양쪽이 10초마다 「살아 있다」 신호를 주고받고, 한참 아무것도 안 오면 상대가 죽은 것으로 보고 닫습니다(Spring 서버는 간격의 3배인 30초).

**안 켜면 두 가지가 깨집니다.**
1. 이동통신망 NAT 처럼 중간에서 조용히 끊겨도 앱은 서버 신호가 끊긴 걸 재지 않아 **재연결을 안 합니다.** 화면은 멀쩡한데 메시지만 안 옵니다.
2. 지하철에서 끊긴 사람을 서버가 못 알아채고, TCP 가 알려 줄 때까지 몇 분씩 **접속 인원에 남습니다.**

운영 nginx 의 300초 유휴 한도는 STOMP 하트비트가 꺼져 있어도 걸리지 않았을 가능성이 큽니다. SockJS 가 25초마다 서버 → 앱으로 `h` 를 보내기 때문입니다. **연결 유지는 한 방향 신호로도 되지만, 죽음 감지는 양방향이어야** 해서 STOMP 하트비트가 필요했습니다([노트 H-1](../pitfalls/H-realtime.md)).

**함정 — 아무것도 안 넣으면 조용히 꺼진다.** 하트비트 값도 스케줄러도 없으면 Spring 은 하트비트를 하지 않습니다(값만 넣고 스케줄러가 없으면 아예 기동이 실패하고, 스케줄러만 붙이면 기본 10초로 켜집니다). 앱이 `heart-beat:10000,10000` 을 요청해도 서버가 `0,0` 으로 답하는 것을 실제로 확인했습니다. 그래서 하트비트 전용 스케줄러(스레드 1개)를 직접 붙였습니다. Spring 이 만드는 브로커용 스케줄러를 주입받으면 같은 설정 안에서 서로를 기다리는 빈 순환이 생겨 따로 둡니다.

이 스케줄러 빈 하나 때문에 Spring Boot 가 `@Scheduled` 용 기본 스케줄러를 만들지 않게 된 일은 [노트 C-7](../pitfalls/C-transaction-boundary.md) 에 따로 적었습니다.

**앱도 켜야 온전합니다.** 서버만 보내면 앱의 연결은 살지만, 서버는 앱이 죽었는지를 여전히 모릅니다(stompjs 의 `heartbeatIncoming` / `heartbeatOutgoing`).

## 8. 「지금 방에 있는 사람」은 구독자로 센다

밀도 TALK 에는 「지금 방을 보고 있는 사람이 누구인가」를 알아야 하는 기능이 있습니다. 서버는 접속을 따로 기록하지 않고, **`/topic/talk/{roomId}` 를 구독 중인 세션**을 셉니다(`SimpUserRegistry`). 앱은 방 화면에 있는 동안만 그 토픽을 구독하므로 구독자가 곧 방에 있는 사람입니다. 하트비트가 끊긴 연결을 정리해 주기 때문에 이 숫자가 맞습니다.

## 9. 서버가 두 대가 되면

지금 브로커(`enableSimpleBroker`)는 **이 서버 메모리 안의 구독 목록**입니다. 서버가 한 대일 때는 문제가 없지만, 두 대가 되면:

| 깨지는 것 | 이유 | 바꿀 방향 |
|---|---|---|
| A 서버에 붙은 사람이 보낸 메시지가 B 서버의 상대에게 안 감 | 구독 목록이 서버마다 따로 있다 | 외부 브로커 중계(`enableStompBrokerRelay` + RabbitMQ 등) 또는 Redis pub/sub 으로 모든 서버에 뿌림 |
| 「지금 방에 있는 사람」이 반쪽만 셈 | 각 서버가 자기 세션만 안다 | 공유 저장소(Redis)에 접속 목록 |
| 알림(SSE)이 안 감 | `userId → 연결` 맵이 서버 메모리 | Redis pub/sub 으로 뿌리고 연결을 가진 서버가 보냄 |

지금 고치지 않은 이유는 한 대인 동안에는 아무것도 깨지지 않고, 브로커를 미리 들이면 운영할 것만 늘기 때문입니다. 늘리는 날의 순서는 [서버가 N대가 되면](../ops/scale-out-readiness.md) 에 있습니다.

## 10. 면접에서 나올 만한 질문

- **WebSocket 과 SSE 를 어떻게 골랐나?** — 앱도 자주 보내면 WebSocket, 서버가 알려 주기만 하면 SSE. 밀도는 채팅이 앞, 알림이 뒤.
- **STOMP 를 왜 얹었나?** — 방별 주소·구독·개인 주소를 직접 만들지 않으려고. Spring 이 `@MessageMapping` 으로 나눠 주고, 브로커가 구독자에게 뿌린다.
- **인증은 어디서 하나?** — 연결 요청에는 헤더를 못 붙이는 환경이 있어 STOMP `CONNECT` 에서 JWT 를 검증하고 principal 에 사용자 id 를 심는다. 방 권한은 구독·전송마다 따로 본다.
- **메시지를 보냈는데 저장이 롤백되면?** — 그래서 커밋 뒤에 보낸다. 트랜잭션 안에서 생기는 신호는 `afterCommit` 예약.
- **연결이 조용히 끊기는 문제는?** — STOMP 하트비트 10초, 양방향, 30초 침묵이면 정리. 연결 유지는 SockJS 의 25초 `h`(서버 → 앱)로도 되지만 죽은 상대를 알려면 양쪽이 서로 확인해야 한다. 아무것도 안 넣으면 Spring 이 조용히 끈다(기본값은 스케줄러를 붙여야 채워진다).
- **STOMP 는 어떤 규약인가, 포트가 따로 있나?** — 명령·헤더·빈 줄·본문·NULL 로 된 글자 형식. WebSocket 안에서 오가서 포트는 HTTPS 443 그대로. 본문 모양은 규약이 아니라 서버 DTO 가 정한다.
- **CONNECTED 는 누가 보내나?** — Spring. `CONNECT` 가 인증 인터셉터를 예외 없이 통과하면 브로커가 수락을 만들고 Spring 이 프레임으로 바꿔 보낸다. 우리가 직접 만드는 서버 프레임은 `MESSAGE` 뿐.
- **업무 오류를 왜 STOMP ERROR 로 안 보내나?** — `ERROR` 는 보내면 연결이 끊긴다. 금칙어·도배는 평범한 메시지로 그 사람 개인 주소에 보내고, 남의 방 접근은 프레임만 버린다.
- **서버를 늘리면?** — 메모리 브로커라 서버 사이에 메시지가 안 건너간다. 외부 브로커 중계나 Redis pub/sub 이 필요하다.
