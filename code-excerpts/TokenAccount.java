package mildo.token.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * 사용자별 베리(토큰) 계정. 사용자당 1행.
 *
 * <p>잔액은 유상(paid)/무상(free)으로 분리 보관한다. 차감 순서는 <b>유료 먼저 → 무료</b>.
 * {@code freeBalance}는 유효한 {@link TokenGrant#getRemaining()} 합과 동기화되는 캐시값이다
 * (조회 성능을 위해 집계값을 들고 있으며, 만료 배치/차감 시 동기화).</p>
 *
 * <p><b>동시 갱신은 비관적 락이 막는다.</b> 적립·차감·회수·만료 모든 경로가 {@code findByUserIdForUpdate}
 * ({@code SELECT … FOR UPDATE})로 읽어 줄을 선다(낙관적 락에서 번복 — 재시도가 없어 충돌이 곧 지급 유실이었다).
 * {@code @Version} 은 그 위의 <b>안전망</b>이다 — 누가 나중에 락 없이 읽고 고치는 경로를 만들면 값이 조용히 사라지는 대신
 * 예외가 난다. 계정이 아직 없을 때의 생성은 유니크 키 + {@code INSERT IGNORE} 가 맡는다(갭 락 데드락 회피).</p>
 */
@Entity
@Table(name = "token_account",
        uniqueConstraints = @UniqueConstraint(name = "uk_token_account_user", columnNames = "user_id"))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TokenAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, unique = true)
    private Long userId;

    /** 유상(충전) 베리 잔액. 유효기간 없음(약관상 상법 소멸시효 5년 형식적 상한). */
    @Column(name = "paid_balance", nullable = false)
    @Builder.Default
    private int paidBalance = 0;

    /** 무상(보너스) 베리 잔액 — token_grant.remaining 합과 동기화되는 캐시값. */
    @Column(name = "free_balance", nullable = false)
    @Builder.Default
    private int freeBalance = 0;

    /** 버전 — 비관적 락 밖에서 잘못 고치는 경로가 생겼을 때의 안전망(주력 동시성 제어는 FOR UPDATE). */
    @Version
    @Column(name = "version")
    private Long version;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** 사용 가능한 총 베리 (유상 + 무상). */
    @Transient
    public int getTotalBalance() {
        return paidBalance + freeBalance;
    }
}
