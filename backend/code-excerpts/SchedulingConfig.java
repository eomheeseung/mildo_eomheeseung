package mildo.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * {@code @Scheduled} 가 쓸 스케줄러를 이름({@code taskScheduler})으로 못박는다(2026-12-07).
 *
 * <p><b>왜.</b> {@code @Scheduled} 의 기본값은 사실상 「한 줄」이다. Boot 기본 스케줄러는 가상 스레드를 켜면
 * {@code SimpleAsyncTaskScheduler}(fixedDelay 를 시간 재는 스레드 하나에서 실행), 끄면 풀 크기 1 이다. 게다가 웹소켓 하트비트용
 * 스케줄러 빈을 등록한 뒤로 Boot 기본값은 아예 물러났고({@code @ConditionalOnMissingBean}), 스케줄러 빈이 여럿인데
 * {@code taskScheduler} 이름이 없어 Framework 최후 수단인 <b>스레드 1개짜리 실행기</b>로 떨어졌다(로그 {@code pool-4-thread-1}).
 * 어느 경로든 약 25개 작업(밀도톡 AI 20초 틱·SSE 하트비트·이벤트·알림 묶음·새벽 배치)이 한 줄로 서서, 하나가 오래 걸리면 뒤가 다
 * 밀린다. 홈 후보 묶음 교체(가끔 20~50초)를 1분마다 넣으면서 드러났다.</p>
 *
 * <p><b>지금.</b> 스레드 {@value #POOL_SIZE}개짜리 풀 — 작업마다 빈 스레드를 잡아 돌아 서로 기다리지 않는다. 같은 작업은 겹쳐 돌지
 * 않는다(풀 스케줄러는 한 작업의 다음 실행을 앞 실행이 끝난 뒤에 잡는다). 대부분 몇 초 안에 끝나고 동시에 길게 도는 건 새벽 배치
 * 몇 개라 이 정도면 남는다.</p>
 *
 * <p><b>가상 스레드 스케줄러({@code SimpleAsyncTaskScheduler})를 쓰지 않는 이유.</b> 일반 실행은 가상 스레드로 나누지만
 * {@code fixedDelay} 작업은 시간 맞추는 스레드 하나에서 그대로 실행한다 — 후보 묶음 교체·밀도톡 AI 틱이 둘 다 fixedDelay 라
 * 다시 한 줄로 선다({@code SchedulingConfigTest} 가 이걸로 실패했다).</p>
 *
 * <p>이름이 {@code taskExecutor} 가 아니므로 {@code @Async} 실행기 선택에는 영향이 없다.</p>
 */
@Configuration
public class SchedulingConfig {

    static final int POOL_SIZE = 8;

    @Bean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(POOL_SIZE);
        scheduler.setThreadNamePrefix("sched-");
        return scheduler;
    }
}
