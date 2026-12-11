package mildo.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration
public class AsyncConfig {

    @Bean(name = "aiCompareExecutor")
    public ExecutorService aiCompareExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * {@code @Async} 의 기본 실행기 — 이름({@code taskExecutor})으로 못박는다(2026-12-07).
     *
     * <p><b>왜.</b> Spring 은 {@code @Async} 실행기를 ① 실행기 타입 빈이 딱 하나면 그것 ② 여럿이면 이름이 {@code taskExecutor} 인 것
     * ③ 없으면 {@code SimpleAsyncTaskExecutor}(부를 때마다 새 <b>플랫폼</b> 스레드, 상한 없음) 순으로 고른다. 우리 앱은 실행기 타입 빈이
     * 여럿(하트비트 스케줄러·{@code taskScheduler}·위 AI 비교용 — 스케줄러 클래스도 실행기 타입)이고 Boot 기본 실행기는 그래서 물러나
     * 있어 ③ 이었다(운영 로그 「More than one TaskExecutor bean found … none is named 'taskExecutor'」). 켜 둔 가상 스레드 설정
     * ({@code spring.threads.virtual.enabled})도 그 Boot 기본 실행기를 통해서만 적용되므로 {@code @Async} 에는 먹지 않았다.</p>
     *
     * <p><b>왜 가상 스레드인가.</b> {@code @Async} 작업(AI 생성·푸시·메일·기록)은 요청 수에 비례해 늘고 대부분 외부를 기다린다 —
     * 가상 스레드는 기다리는 동안 OS 스레드를 놓아 준다. 동시 실행 상한은 실행기가 아니라 보호할 자원 앞에서 건다(AI 는
     * {@code AiConcurrencyLimiter}). 개수가 고정인 예약 작업({@link SchedulingConfig})은 반대로 플랫폼 스레드 풀이다.</p>
     *
     * <p>pinning 확인: {@code synchronized} 안에서 기다리는 곳은 기동 후 한 번 도는 적재(유형표·기준 사진)와 메모리만 만지는 곳,
     * 스케줄러 경로뿐이다. AI·DB 호출 코드는 이미 요청 처리(가상 스레드)에서도 같은 경로로 돈다.</p>
     */
    @Bean(name = "taskExecutor")
    public SimpleAsyncTaskExecutor taskExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("async-");
        executor.setVirtualThreads(true);
        return executor;
    }
}
