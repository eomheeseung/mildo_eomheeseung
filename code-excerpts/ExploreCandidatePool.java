package mildo.explore.service.assembler;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 */
@Slf4j
@Component
public class ExploreCandidatePool {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final Duration TTL = Duration.ofSeconds(60);

    /** 후보 쿼리는 「나 빼고」를 받는다 — 묶음은 모두를 담고 보는 사람은 꺼낼 때 뺀다. id 는 1부터라 0 은 아무도 아니다. */
    private static final Long NOBODY = 0L;

    /** 성별 하나의 묶음. personality 는 키가 있으면 페르소나가 있는 것(값은 null 일 수 있다). */
    record Snapshot(LocalDate day, List<User> users, Set<Long> ids,
                    Map<Long, Map<String, Object>> personality, Map<Long, LocalDate> lastVisitBefore) {
    }

    private final UserRepository userRepository;
    private final PersonaRepository personaRepository;
    private final UserVisitDayRepository visitRepository;
    private final Supplier<Clock> clock;
    private final Cache<String, Snapshot> cache;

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
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(TTL)
                .ticker(ticker)
                .maximumSize(10)
                .build();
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

    private Snapshot snapshot(String gender) {
        LocalDate today = today();
        Snapshot s = cache.get(gender, g -> load(g, today));
        if (!s.day().equals(today)) {
            cache.invalidate(gender);
            s = cache.get(gender, g -> load(g, today));
        }
        return s;
    }

    private List<Snapshot> liveSnapshots() {
        List<Snapshot> live = new ArrayList<>();
        for (String key : List.copyOf(cache.asMap().keySet())) {
            Snapshot s = cache.getIfPresent(key);   // 만료된 건 여기서 null
            if (s != null) {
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
        Map<Long, Map<String, Object>> personality = ids.isEmpty() ? Map.of() : loadPersonalities(ids);
        Map<Long, LocalDate> visits = ids.isEmpty() ? Map.of() : loadVisits(ids, today);
        log.info("[CANDIDATE_POOL] 적재 gender={} users={} ms={}", gender, users.size(),
                System.currentTimeMillis() - started);
        return new Snapshot(today, users, Set.copyOf(ids),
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
