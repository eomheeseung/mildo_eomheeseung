/* 발췌: 1:1 채팅 전송 확인 (clientMsgId) — 서버와 합의한 계약을 따르는 순수 함수
 *
 * 1:1 은 보내자마자 말풍선을 그린다(낙관적 표시). 소켓에 쓰기만 하면 성공으로 보던 것을,
 * 같은 clientMsgId 가 달린 **내 에코**가 돌아와야 「보냄」으로 확정하도록 바꾼다.
 *   sending → (에코) sent
 *   sending → (10초 무응답·chat-error) failed → (다시 보내기, 같은 clientMsgId) sending
 * ★failed 뒤에 늦게 온 에코도 sent 로 되돌린다 — 서버엔 이미 저장된 경우다.
 * ★옛 서버(에코에 clientMsgId 키 자체가 없음)면 같은 내용의 가장 오래된 sending 말풍선과 짝짓는다.
 *   그래서 앱이 서버보다 먼저 나가도 「전부 10초 뒤 실패」가 되지 않는다.
 *
 * 화면과 떨어진 순수 함수만 둔다(단위 테스트 20개).
 *
 * 화면 쪽(발췌 밖):
 *   - 보낼 때 sending 말풍선 + 10초 타이머, 내 에코 → applyMyEcho, 타이머 만료 → markTimedOut
 *   - chat-error → markFailed(clientMsgId), 이어서 목록 재조회 → mergeServerList
 *   - 소켓 재연결 뒤 sending·failed 가 남아 있으면 목록을 조용히 다시 받아 mergeServerList
 *     (서버가 옛 연결의 메시지를 늦게 저장하고 에코를 끊긴 세션으로 보내는 경우) */

export type SendStatus = 'sending' | 'sent' | 'failed';

export interface ConfirmMsg {
  messageId: number;
  senderId: number;
  senderName: string;
  content: string;
  imageUrls?: string[];
  messageType: 'TEXT' | 'IMAGE' | 'SYSTEM';
  isRead: boolean;
  createdAt: string;
  isMine: boolean;
  /** 내가 보낸 메시지의 전송 번호. 서버 목록·에코에도 실려 온다(옛 서버는 없음) */
  clientMsgId?: string | null;
  /** 내가 이 화면에서 보낸 임시 말풍선만 갖는다. 없으면 서버 기준 메시지(= 보냄) */
  sendStatus?: SendStatus;
}

export interface EchoLike {
  messageId: number;
  senderId: number;
  senderName: string;
  content: string;
  imageUrls?: string[] | null;
  messageType: 'TEXT' | 'IMAGE' | 'SYSTEM';
  createdAt: string;
  clientMsgId?: string | null;
}

/** 전송 1회당 하나. 재전송에는 같은 값을 그대로 쓴다(서버가 중복 저장을 막는다). */
export function newClientMsgId(): string {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === 'x' ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

const isPending = (m: ConfirmMsg) => m.sendStatus === 'sending' || m.sendStatus === 'failed';

const sameImages = (a?: string[] | null, b?: string[] | null) => {
  const x = a ?? [];
  const y = b ?? [];
  return x.length === y.length && x.every((u, i) => u === y[i]);
};

/** 내 에코(senderId === 나)를 목록에 반영한다. 목록은 최신이 앞(inverted). */
export function applyMyEcho<T extends ConfirmMsg>(list: T[], echo: EchoLike): T[] {
  const hasKey = Object.prototype.hasOwnProperty.call(echo, 'clientMsgId');
  const cid = echo.clientMsgId ?? null;

  // 짝이 되는 임시 말풍선 찾기
  let idx = -1;
  if (cid) {
    idx = list.findIndex((m) => isPending(m) && m.clientMsgId === cid);
  } else if (!hasKey) {
    // 옛 서버: 같은 내용의 **가장 오래된** sending (목록 뒤쪽이 오래된 것)
    for (let i = list.length - 1; i >= 0; i--) {
      const m = list[i];
      if (m.sendStatus === 'sending' && m.messageType === echo.messageType
        && (m.content || '') === (echo.content || '') && sameImages(m.imageUrls, echo.imageUrls)) { idx = i; break; }
    }
  }

  const already = list.some((m) => m.messageId === echo.messageId);
  if (already) {
    // 서버 메시지는 이미 있다(재전송 에코·목록 재조회 뒤) → 남은 임시 말풍선만 치운다
    return idx >= 0 ? list.filter((_, i) => i !== idx) : list;
  }

  if (idx >= 0) {
    const temp = list[idx];
    const confirmed = {
      ...temp,
      messageId: echo.messageId,
      createdAt: echo.createdAt,
      imageUrls: echo.imageUrls ?? temp.imageUrls,
      clientMsgId: cid ?? temp.clientMsgId ?? null,
      sendStatus: 'sent' as SendStatus,
    };
    const next = list.slice();
    next[idx] = confirmed;
    return next;
  }

  // 짝이 없다 — 같은 계정의 다른 기기·웹에서 보낸 메시지. 버리지 않고 내 메시지로 넣는다
  const fresh = {
    messageId: echo.messageId,
    senderId: echo.senderId,
    senderName: echo.senderName,
    content: echo.content,
    imageUrls: echo.imageUrls ?? undefined,
    messageType: echo.messageType,
    isRead: false,
    createdAt: echo.createdAt,
    isMine: true,
    clientMsgId: cid,
  } as T;
  return [fresh, ...list];
}

/** 10초 안에 에코가 없을 때 — 아직 sending 인 것만 failed 로 */
export function markTimedOut<T extends ConfirmMsg>(list: T[], clientMsgId: string): T[] {
  let changed = false;
  const next = list.map((m) => {
    if (m.clientMsgId === clientMsgId && m.sendStatus === 'sending') { changed = true; return { ...m, sendStatus: 'failed' as SendStatus }; }
    return m;
  });
  return changed ? next : list;
}

/** chat-error. clientMsgId 가 실려 오면 그 하나만, 없으면(옛 계약·닫힌 방) 보내는 중인 것 전부 failed.
 *  ★전부 실패로 돌려도 안전하다 — 실제로 저장된 것은 에코(늦어도)나 목록 재조회로 sent 가 된다. */
export function markFailed<T extends ConfirmMsg>(list: T[], clientMsgId?: string | null): T[] {
  let changed = false;
  const next = list.map((m) => {
    const hit = clientMsgId ? m.clientMsgId === clientMsgId && isPending(m) : m.sendStatus === 'sending';
    if (hit && m.sendStatus !== 'failed') { changed = true; return { ...m, sendStatus: 'failed' as SendStatus }; }
    return m;
  });
  return changed ? next : list;
}

/** 다시 보내기 직전 — failed → sending */
export function markResending<T extends ConfirmMsg>(list: T[], clientMsgId: string): T[] {
  return list.map((m) => (m.clientMsgId === clientMsgId && m.sendStatus === 'failed' ? { ...m, sendStatus: 'sending' as SendStatus } : m));
}

/** 서버 목록으로 갈아끼울 때, 아직 확정 안 된 내 임시 말풍선(sending·failed)은 살린다.
 *  ★서버 목록에 같은 clientMsgId 가 있으면 그 임시 말풍선은 버린다 — 서버엔 이미 갔다(= sent).
 *  최신이 앞으로 오게 다시 정렬한다. */
export function mergeServerList<T extends ConfirmMsg>(server: T[], local: T[]): T[] {
  const serverCids = new Set(server.map((m) => m.clientMsgId).filter((c): c is string => !!c));
  const keep = local.filter((m) => isPending(m) && !(m.clientMsgId && serverCids.has(m.clientMsgId)));
  if (keep.length === 0) return server;
  return [...keep, ...server].sort((a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime());
}

/** 읽음 수신 — 보내는 중·실패한 말풍선은 상대가 읽을 수 없으니 빼고 */
export function markMineRead<T extends ConfirmMsg>(list: T[]): T[] {
  return list.map((m) => (m.isMine && !isPending(m) ? { ...m, isRead: true } : m));
}
