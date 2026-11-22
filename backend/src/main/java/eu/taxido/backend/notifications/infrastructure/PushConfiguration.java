package eu.taxido.backend.notifications.infrastructure;

import eu.taxido.backend.notifications.application.PushProvider;
import eu.taxido.backend.notifications.application.PushSettings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties(PushSettings.class)
public class PushConfiguration {
    @Bean @org.springframework.context.annotation.Lazy @ConditionalOnMissingBean(PushProvider.class)
    PushProvider pushProvider(PushSettings settings) throws java.io.IOException {
        if(!settings.enabled()) return (token,data,ttl)->new PushProvider.Result(PushProvider.Outcome.UNAVAILABLE,java.time.Duration.ZERO);
        return new FcmHttpProvider(settings);
    }
    @Bean
    ThreadPoolTaskScheduler pushScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(1);scheduler.setThreadNamePrefix("push-worker-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);scheduler.setAwaitTerminationSeconds(25);return scheduler;
    }
    @Bean(name="taskScheduler") @ConditionalOnMissingBean(name="taskScheduler")
    ThreadPoolTaskScheduler applicationScheduler() {
        // A sole push TaskScheduler would also become the default for existing unqualified AD03/Identity jobs.
        var scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(1);scheduler.setThreadNamePrefix("scheduling-");return scheduler;
    }
}
