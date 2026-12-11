package eu.taxido.backend.configuration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = "taskScheduler")
    ThreadPoolTaskScheduler taskScheduler() {
        return singleThreadScheduler("scheduling-");
    }

    // Finish executor destruction before releasing resources used by the provider workers.
    @Bean
    @DependsOn("goPayLifecycle")
    ThreadPoolTaskScheduler goPayScheduler() {
        return providerScheduler("gopay-worker-");
    }

    @Bean
    @DependsOn("identityEmailDispatcher")
    ThreadPoolTaskScheduler identityMailScheduler() {
        return providerScheduler("identity-mail-");
    }

    private static ThreadPoolTaskScheduler providerScheduler(String threadPrefix) {
        var scheduler = singleThreadScheduler(threadPrefix);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }

    private static ThreadPoolTaskScheduler singleThreadScheduler(String threadPrefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(threadPrefix);
        return scheduler;
    }
}
