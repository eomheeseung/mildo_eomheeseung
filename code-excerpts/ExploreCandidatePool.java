package mildo.explore.service.assembler;

import com.github.benmanes.caffeine.cache.Ticker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import mildo.activity.repository.UserVisitDayRepository;
import mildo.auth.entity.User;
import mildo.auth.repository.UserRepository;
import mildo.persona.repository.PersonaRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 홈·탐색 후보 공용 묶음 (발췌, 결정 §36) — 성별별로 「후보 전원 + 성격(personality) + 어제까지 마지막 방문일」을
 * <b>60초 동안 모든 보는 사람이 같이 쓴다.</b>
 *
 * <p><b>왜.</b> 홈 picks·today-picks·탐색이 요청마다 반대 성별 전원과 그 성격을 DB 에서 다시 읽었다(홈 한 번 열 때 최소 두 번).
 * 운영 DB 는 여러 서비스가 같이 쓰는 공용 서버이고 메모리 캐시가 128MB 라 이 데이터가 자주 밀려난다 — 밀려나면 디스크에서 읽느라
 * 요청마다 1~4초가 걸렸다(12/01 오전 picks 중앙값 1.43초, 같은 순간 가벼운 API 는 10ms). 이 셋은 보는 사람과 무관하므로
 * 한 번 읽어 나눠 쓴다. 1분에 성별당 3쿼리만 DB 에 간다.</p>
 *
 * <p><b>여기 담지 않는 것.</b> 숨김·신고·신청·매칭·지인 차단·제재·좋아요·사진 공개는 보는 사람별이라 지금처럼 요청마다
 * 새로 읽는다({@link ExploreCandidateFilter}, {@link ExploreUserAssembler}). 그래서 내가 한 일은 바로 반영되고,
 * 남의 프로필 변경·탈퇴·새 가입만 최대 60초 늦다. 탈퇴·노출 차단은 필터의 {@code isActive} 가 이 묶음의 엔티티를 보므로
 * 최대 60초 카드가 남을 수 있다 — 눌러도 프로필 쪽 가드가 막는다.</p>
 *
 * <p><b>엔티티 공유.</b> User 는 연관관계가 없는 평면 엔티티라 트랜잭션 밖에서 읽어도 지연 로딩 문제가 없다. 이 목록의 객체를
 * 고치는 코드가 없어야 한다(읽기 전용). 돌려주는 목록은 수정 불가다.</p>
 *
 * <p>자정이 지나면 방문 기준일이 바뀌므로 60초 안이어도 버리고 새로 읽는다. 서버 한 대 전제(메모리 캐시).</p>
 *
 * <p><b>교체는 스케줄러가, 요청은 읽기만(2026-12-07).</b> 처음엔 Caffeine {@code expireAfterWrite(60초)} 라 만료 뒤 첫 요청이
 * 그 자리에서 DB 를 읽고, 같은 성별의 다른 요청은 그 적재가 끝나길 기다렸다. 적재는 보통 0.5초인데 한동안 아무도 안 읽어
 * 공용 DB 캐시에서 밀려난 뒤엔 5~50초가 걸렸다(12/03~06 하루 4~11번, 1시간 넘게 쉬고 읽으면 12% 가 5초 초과) — 그동안
 * 그 성별 홈이 통째로 멈췄다. 이제 {@link #refresh} 가 1분마다 두 성별을 미리 읽어 갈아 끼우고, 요청은 메모리 묶음만 본다.
 * 계속 읽으니 DB 캐시에서 밀려날 틈도 줄어든다. 교체가 실패하면 직전 묶음을 쓴다.</p>
 *
 * <p>Caffeine 의 {@code refreshAfterWrite} 로는 부족하다 — 요청이 와야 갱신을 시작하므로, 문제의 「오래 쉬고 첫 요청」은
 * 이미 만료돼 결국 기다린다. 요청이 직접 읽는 건 이제 기동 직후·자정 직후·묶음이 {@link #MAX_AGE} 를 넘겼을 때(스케줄러가
 * 멈춘 경우)뿐이다. 적재 잠금은 성별별 {@link ReentrantLock} — {@code synchronized} 는 Java 21 가상 스레드가 블로킹 I/O
 * 동안 운반 스레드를 붙잡는다(pinning).</p>
 */
@Slf4j
@Component
public class ExploreCandidatePool {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 이보다 오래된 묶음은 쓰지 않고 요청이 직접 다시 읽는다 — 스케줄러가 멈췄을 때의 안전장치. 평소엔 1분마다 교체된다. */
    static final Duration MAX_AGE = Duration.ofMinutes(5);

    /** 스케줄러가 미리 읽어 둘 성별. 요청으로 생긴 다른 키가 있으면 그것도 같이 교체한다. */
    private static final List<String> GENDERS = List.of("MALE", "FEMALE");

    /** 후보 쿼리는 「나 빼고」를 받는다 — 묶음은 모두를 담고 보는 사람은 꺼낼 때 뺀다. id 는 1부터라 0 은 아무도 아니다. */
    private static final Long NOBODY = 0L;

    /** 성별 하나의 묶음. personality 는 키가 있으면 페르소나가 있는 것(값은 null 일 수 있다). */
    record Snapshot(LocalDate day, long loadedAtNanos, List<User> users, Set<Long> ids,
                    Map<Long, Map<String, Object>> personality, Map<Long, LocalDate> lastVisitBefore) {
    }

    private final UserRepository userRepository;
    private final PersonaRepository personaRepository;
    private final UserVisitDayRepository visitRepository;
    private final Supplier<Clock> clock;
    private final Ticker ticker;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    @Autowired
    public ExploreCandidatePool(UserRepository userRepository, PersonaRepository personaRepository,
                                UserVisitDayRepository visitRepository) {
        this(userRepository, personaRepository, visitRepository, Ticker.systemTicker(), () -> Clock.system(KST));
    }

    /** 테스트용 — 시간 흐름(만료)과 날짜(자정)를 바꿔 볼 수 있게 받는다. */
    ExploreCandidatePool(UserRepository userRepository, PersonaRepository personaRepository,
                         UserVisitDayRepository visitRepository, Ticker ticker, Supplier<Clock> clock) {
        this.userRepository = userRepository;
        this.personaRepository = personaRepository;
        this.visitRepository = visitRepository;
        this.clock = clock;
        this.ticker = ticker;
    }

    /**
     * 1분마다 두 성별 묶음을 새로 읽어 갈아 끼운다. 요청은 이걸 기다리지 않고 직전 묶음을 쓴다.
     * 실패하면 직전 묶음을 그대로 두고 경고만 남긴다(다음 회차에 다시 시도, 5분 넘으면 요청이 직접 읽음).
     */
    @Scheduled(fixedDelayString = "PT60S", initialDelayString = "PT60S")
    public void refresh() {
        Set<String> genders = new LinkedHashSet<>(GENDERS);
        genders.addAll(snapshots.keySet());
        LocalDate today = today();
        for (String gender : genders) {
            ReentrantLock lock = lockOf(gender);
            lock.lock();
            try {
                snapshots.put(gender, load(gender, today));
            } catch (RuntimeException e) {
                log.warn("[CANDIDATE_POOL] 교체 실패 — 직전 묶음 유지 gender={} cause={}", gender, e.toString());
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * 노출 가능한 반대 성별 후보(쿼리 조건은 {@code findByGenderAndIdNot} 그대로) — 보는 사람 본인은 뺀다. 순서는 쿼리 순서.
     * 보는 사람별 필터는 호출부가 {@link ExploreCandidateFilter} 로 건다.
     */
    public List<User> candidates(String gender, Long viewerId) {
        return snapshot(gender).users().stream()
                .filter(u -> !u.getId().equals(viewerId))
                .toList();
    }

    /**
     * 후보별 활성 페르소나의 personality. 키가 있으면 페르소나가 있는 것이고 값은 null 일 수 있다.
     * 묶음에 있는 사람은 묶음에서, 없는 사람만 DB 에서 읽는다.
     */
    public Map<Long, Map<String, Object>> personalities(Collection<Long> userIds) {
        Map<Long, Map<String, Object>> out = new HashMap<>();
        List<Long> misses = new ArrayList<>();
        List<Snapshot> live = liveSnapshots();
        for (Long id : userIds) {
            Snapshot s = holder(live, id);
            if (s == null) {
                misses.add(id);
            } else if (s.personality().containsKey(id)) {
                out.put(id, s.personality().get(id));
            }
        }
        if (!misses.isEmpty()) {
            out.putAll(loadPersonalities(misses));
        }
        return out;
    }

    /**
     * {@code before} 이전 마지막 방문일. 방문 기록이 없으면 키가 없다. 묶음이 같은 날 기준일 때만 묶음에서 준다.
     */
    public Map<Long, LocalDate> lastVisitDatesBefore(List<Long> userIds, LocalDate before) {
        Map<Long, LocalDate> out = new HashMap<>();
        List<Long> misses = new ArrayList<>();
        List<Snapshot> live = liveSnapshots().stream().filter(s -> s.day().equals(before)).toList();
        for (Long id : userIds) {
            Snapshot s = holder(live, id);
            if (s == null) {
                misses.add(id);
            } else if (s.lastVisitBefore().containsKey(id)) {
                out.put(id, s.lastVisitBefore().get(id));
            }
        }
        if (!misses.isEmpty()) {
            out.putAll(loadVisits(misses, before));
        }
        return out;
    }

    /** 쓸 수 있는 묶음이 있으면 잠금 없이 바로 준다. 없을 때(기동·자정·5분 초과)만 성별별로 한 번 읽고 나머지는 기다린다. */
    private Snapshot snapshot(String gender) {
        LocalDate today = today();
        Snapshot s = snapshots.get(gender);
        if (usable(s, today)) {
            return s;
        }
        ReentrantLock lock = lockOf(gender);
        lock.lock();
        try {
            s = snapshots.get(gender);   // 기다리는 사이 다른 요청·스케줄러가 채웠을 수 있다
            if (usable(s, today)) {
                return s;
            }
            s = load(gender, today);
            snapshots.put(gender, s);
            return s;
        } finally {
            lock.unlock();
        }
    }

    private boolean usable(Snapshot s, LocalDate today) {
        return s != null && s.day().equals(today) && young(s);
    }

    private boolean young(Snapshot s) {
        return ticker.read() - s.loadedAtNanos() <= MAX_AGE.toNanos();
    }

    private ReentrantLock lockOf(String gender) {
        return locks.computeIfAbsent(gender, g -> new ReentrantLock());
    }

    private List<Snapshot> liveSnapshots() {
        List<Snapshot> live = new ArrayList<>();
        for (Snapshot s : snapshots.values()) {
            if (young(s)) {
                live.add(s);
            }
        }
        return live;
    }

    private static Snapshot holder(List<Snapshot> snapshots, Long id) {
        for (Snapshot s : snapshots) {
            if (s.ids().contains(id)) {
                return s;
            }
        }
        return null;
    }

    private Snapshot load(String gender, LocalDate today) {
        long started = System.currentTimeMillis();
        List<User> users = List.copyOf(userRepository.findByGenderAndIdNot(gender, NOBODY));
        List<Long> ids = users.stream().map(User::getId).toList();
        long afterUsers = System.currentTimeMillis();
        Map<Long, Map<String, Object>> personality = ids.isEmpty() ? Map.of() : loadPersonalities(ids);
        long afterPersonality = System.currentTimeMillis();
        Map<Long, LocalDate> visits = ids.isEmpty() ? Map.of() : loadVisits(ids, today);
        long done = System.currentTimeMillis();
        // 쿼리별 시간(12/07) — 느린 적재가 어느 쿼리 탓인지 가르기 위해. 「ms=」는 예전 집계 스크립트가 읽는 합계라 그대로 둔다.
        log.info("[CANDIDATE_POOL] 적재 gender={} users={} ms={} (users={} personality={} visits={})", gender, users.size(),
                done - started, afterUsers - started, afterPersonality - afterUsers, done - afterPersonality);
        return new Snapshot(today, ticker.read(), users, Set.copyOf(ids),
                java.util.Collections.unmodifiableMap(personality),
                java.util.Collections.unmodifiableMap(visits));
    }

    /** 한 회원에 활성 페르소나가 둘이면 실패시킨다 — 예전 조립기(Collectors.toMap)와 같은 동작. */
    private Map<Long, Map<String, Object>> loadPersonalities(Collection<Long> ids) {
        Map<Long, Map<String, Object>> map = new HashMap<>();
        for (Object[] row : personaRepository.findActivePersonalityByUserIds(ids)) {
            Long userId = (Long) row[0];
            if (map.containsKey(userId)) {
                throw new IllegalStateException("Duplicate key " + userId);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> p = (Map<String, Object>) row[1];
            map.put(userId, p);
        }
        return map;
    }

    private Map<Long, LocalDate> loadVisits(List<Long> ids, LocalDate before) {
        return visitRepository.findLastVisitDatesBefore(ids, before).stream()
                .collect(Collectors.toMap(r -> (Long) r[0], r -> (LocalDate) r[1], (a, b) -> a, HashMap::new));
    }

    private LocalDate today() {
        return LocalDate.now(clock.get().withZone(KST));
    }
}
