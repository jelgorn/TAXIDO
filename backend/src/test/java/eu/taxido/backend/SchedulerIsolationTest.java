package eu.taxido.backend;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import eu.taxido.backend.bookings.application.BookingSearchPolicy;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.infrastructure.BookingExpirationWorker;
import eu.taxido.backend.configuration.SchedulingConfiguration;
import eu.taxido.backend.dispatch.application.AutomaticDispatchCoordination;
import eu.taxido.backend.dispatch.application.AutomaticDispatchOrchestrator;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.AutomaticOrchestrationSettings;
import eu.taxido.backend.dispatch.application.DispatchPolicy;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchWorker;
import eu.taxido.backend.dispatch.infrastructure.DispatchReconciliationWorker;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.PasswordResetLinks;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.RegistrationRepository;
import eu.taxido.backend.identity.application.IdentityRateLimiter;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayWorker;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.DefaultLifecycleProcessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SchedulerIsolationTest {
    private static final Duration PERIOD = Duration.ofMillis(100);
    private static final Duration LAG_BUDGET = Duration.ofMillis(500);
    private static final int INTERVALS = 5;

    enum Blocked { GOPAY, SMTP, BOTH }

    @ParameterizedTest
    @EnumSource(Blocked.class)
    void coreTicksContinueWithinBudgetWhileProviderIsBlocked(Blocked blocked) throws Exception {
        try (var fixture = new Fixture(blocked)) {
            long start = System.nanoTime();
            if (blocked != Blocked.SMTP) start = fixture.goPay.awaitEntry();
            if (blocked != Blocked.GOPAY) start = Math.max(start, fixture.smtp.awaitEntry());

            var dispatch = fixture.dispatch.maxLagAfter(start, "scheduling-");
            var bookingExpiry = fixture.bookingExpiry.maxLagAfter(start, "scheduling-");
            var offerExpiry = fixture.offerExpiry.maxLagAfter(start, "scheduling-");
            System.out.printf("TXD-002 %s lag in us (%d intervals, %d ms period): dispatch=%d bookingExpiry=%d offerExpiry=%d%n",
                    blocked, INTERVALS, PERIOD.toMillis(), dispatch.toNanos() / 1000,
                    bookingExpiry.toNanos() / 1000, offerExpiry.toNanos() / 1000);
            assertThat(List.of(dispatch, bookingExpiry, offerExpiry)).allSatisfy(lag -> assertThat(lag).isLessThan(LAG_BUDGET));

            if (blocked != Blocked.GOPAY) {
                fixture.smtp.assertBlocked("identity-mail-");
                verify(fixture.mail, times(1)).send(any(MimeMessage.class));
            }
            if (blocked == Blocked.SMTP) {
                assertThat(fixture.paymentTicks.maxLagAfter(start, "gopay-worker-")).isLessThan(LAG_BUDGET);
            } else {
                fixture.goPay.assertBlocked("gopay-worker-");
                verify(fixture.lifecycle, times(1)).runBatch();
            }
        }
    }

    @Test
    void closingContextCancelsBlockedTicksAndRejectsNewTasks() throws Exception {
        try (var fixture = new Fixture(Blocked.BOTH)) {
            fixture.goPay.awaitEntry();
            fixture.smtp.awaitEntry();
            var paymentScheduler = fixture.scheduler("goPayScheduler");
            var mailScheduler = fixture.scheduler("identityMailScheduler");
            var paymentStoppedBeforeDisposal = new AtomicBoolean();
            var mailStoppedBeforeDisposal = new AtomicBoolean();
            var beans = fixture.context.getDefaultListableBeanFactory();
            beans.registerDisposableBean("goPayLifecycle", () -> paymentStoppedBeforeDisposal.set(
                    paymentScheduler.getScheduledThreadPoolExecutor().isTerminated()));
            beans.registerDisposableBean("identityEmailDispatcher", () -> mailStoppedBeforeDisposal.set(
                    mailScheduler.getScheduledThreadPoolExecutor().isTerminated()));
            fixture.context.close();

            assertThat(paymentStoppedBeforeDisposal).isTrue();
            assertThat(mailStoppedBeforeDisposal).isTrue();
            for (var scheduler : List.of(paymentScheduler, mailScheduler)) {
                assertThat(scheduler.getScheduledThreadPoolExecutor().isTerminated()).isTrue();
                assertThat(scheduler.getScheduledThreadPoolExecutor().getQueue()).isEmpty();
                assertThatThrownBy(() -> scheduler.schedule(() -> { }, Instant.now()))
                        .isInstanceOf(TaskRejectedException.class);
            }
            assertThat(fixture.goPay.interrupted.getCount()).isZero();
            assertThat(fixture.smtp.interrupted.getCount()).isZero();
            verify(fixture.lifecycle, times(1)).runBatch();
            verify(fixture.mail, times(1)).send(any(MimeMessage.class));
            verifyNoInteractions(fixture.resets);
        }
    }

    private record Tick(long time, String thread) {
        static Tick now() { return new Tick(System.nanoTime(), Thread.currentThread().getName()); }
    }

    private static final class Probe {
        private final LinkedBlockingQueue<Tick> ticks = new LinkedBlockingQueue<>();

        void record() { ticks.add(Tick.now()); }

        Duration maxLagAfter(long start, String threadPrefix) throws InterruptedException {
            Tick previous;
            do { previous = next(threadPrefix); } while (previous.time() < start);
            assertThat(Duration.ofNanos(previous.time() - start)).isLessThan(PERIOD.plus(LAG_BUDGET));
            long maximum = 0;
            for (int i = 0; i < INTERVALS; i++) {
                var next = next(threadPrefix);
                maximum = Math.max(maximum, next.time() - previous.time() - PERIOD.toNanos());
                previous = next;
            }
            return Duration.ofNanos(maximum);
        }

        private Tick next(String threadPrefix) throws InterruptedException {
            var tick = ticks.poll(2, TimeUnit.SECONDS);
            assertThat(tick).as("scheduled tick on %s", threadPrefix).isNotNull();
            assertThat(tick.thread()).startsWith(threadPrefix);
            return tick;
        }
    }

    private static final class ProviderBlock {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);
        private final CountDownLatch exited = new CountDownLatch(1);
        private Tick entry;

        void hold() {
            entry = Tick.now();
            entered.countDown();
            try {
                assertThat(release.await(10, TimeUnit.SECONDS)).as("fixture released").isTrue();
            } catch (InterruptedException stopped) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            } finally {
                exited.countDown();
            }
        }

        long awaitEntry() throws InterruptedException {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            return entry.time();
        }

        void assertBlocked(String threadPrefix) {
            assertThat(entry.thread()).startsWith(threadPrefix);
            assertThat(exited.getCount()).isOne();
        }
    }

    private static final class Fixture implements AutoCloseable {
        final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        final Probe dispatch = new Probe(), bookingExpiry = new Probe(), offerExpiry = new Probe(), paymentTicks = new Probe();
        final ProviderBlock goPay = new ProviderBlock(), smtp = new ProviderBlock();
        final GoPayLifecycle lifecycle = mock(GoPayLifecycle.class);
        final JavaMailSender mail = mock(JavaMailSender.class);
        final PasswordResetRepository resets = mock(PasswordResetRepository.class);

        Fixture(Blocked blocked) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("scheduler-fixture", Map.of(
                    "taxido.dispatch.automatic.worker-enabled", true, "taxido.dispatch.automatic.poll-delay", PERIOD.toString(),
                    "taxido.bookings.search.worker-enabled", true, "taxido.bookings.search.poll-delay", PERIOD.toString(),
                    "taxido.dispatch.offers.worker-enabled", true, "taxido.dispatch.offers.poll-delay", PERIOD.toString(),
                    "taxido.payments.gopay.worker-enabled", true, "taxido.payments.gopay.poll-delay", PERIOD.toString())));
            context.registerBean("lifecycleProcessor", DefaultLifecycleProcessor.class, () -> {
                var processor = new DefaultLifecycleProcessor();
                processor.setTimeoutPerShutdownPhase(200);
                return processor;
            });
            context.register(SchedulingConfiguration.class, AutomaticDispatchWorker.class, BookingExpirationWorker.class,
                    DispatchReconciliationWorker.class, GoPayWorker.class);
            registerCore();
            registerProviders(blocked);
            context.refresh();
        }

        private void registerCore() {
            var coordination = mock(AutomaticDispatchCoordination.class);
            when(coordination.due()).thenAnswer(call -> { dispatch.record(); return List.of(); });
            var orchestrator = mock(AutomaticDispatchOrchestrator.class);
            when(orchestrator.dispatchEnabled()).thenReturn(true);
            var automatic = mock(AutomaticDispatchSettings.class);
            when(automatic.enabled()).thenReturn(true);
            when(automatic.provider()).thenReturn("GOOGLE");
            when(automatic.roundDeadline()).thenReturn(Duration.ofSeconds(4));
            var policy = mock(DispatchPolicy.class);
            when(policy.enabled()).thenReturn(true);
            var search = mock(BookingSearchPolicy.class);
            when(search.enabled()).thenReturn(true);
            when(search.deadline(Instant.EPOCH)).thenReturn(Instant.EPOCH.plusSeconds(60));
            var locations = mock(DriverLocationPolicy.class);
            when(locations.freshness()).thenReturn(Duration.ofSeconds(30));
            var bookings = mock(BookingService.class);
            when(bookings.expireDueBatch()).thenAnswer(call -> { bookingExpiry.record(); return 0; });
            var offers = mock(DispatchService.class);
            when(offers.reconcileBatch()).thenAnswer(call -> { offerExpiry.record(); return 0; });

            context.registerBean(AutomaticDispatchCoordination.class, () -> coordination);
            context.registerBean(AutomaticDispatchOrchestrator.class, () -> orchestrator);
            context.registerBean(AutomaticOrchestrationSettings.class, () -> new AutomaticOrchestrationSettings(
                    true, PERIOD, 20, 2, Duration.ofSeconds(30), Duration.ofSeconds(2), Duration.ofMinutes(1),
                    12, Duration.ofSeconds(15), Duration.ofMinutes(15)));
            context.registerBean(AutomaticDispatchSettings.class, () -> automatic);
            context.registerBean(DispatchPolicy.class, () -> policy);
            context.registerBean(BookingSearchPolicy.class, () -> search);
            context.registerBean(DriverLocationPolicy.class, () -> locations);
            context.registerBean(BookingService.class, () -> bookings);
            context.registerBean(DispatchService.class, () -> offers);
        }

        private void registerProviders(Blocked blocked) {
            when(lifecycle.runBatch()).thenAnswer(call -> {
                paymentTicks.record();
                if (blocked != Blocked.SMTP) goPay.hold();
                return 0;
            });
            context.registerBean(GoPayLifecycle.class, () -> lifecycle);
            context.registerBean(GoPayOperationRepository.class, () -> mock(GoPayOperationRepository.class));
            context.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);

            var repository = mock(IdentityRepository.class);
            var codes = mock(VerificationCodes.class);
            when(codes.available()).thenReturn(true);
            var registrations = mock(RegistrationRepository.class);
            when(registrations.claim(any())).thenReturn(
                    Optional.of(new RegistrationRepository.Delivery(UUID.randomUUID(), "fixture@example.test", false)),
                    Optional.empty());
            when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
            doAnswer(call -> {
                if (blocked != Blocked.GOPAY) smtp.hold();
                if (Thread.currentThread().isInterrupted()) throw new MailSendException("Interrupted SMTP fixture");
                return null;
            }).when(mail).send(any(MimeMessage.class));
            var manager = mock(PlatformTransactionManager.class);
            when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
            context.registerBean(IdentityEmailDispatcher.class, () -> new IdentityEmailDispatcher(repository,
                    mock(TokenSecrets.class), new TransactionTemplate(manager), mail, Clock.systemUTC(), true,
                    resets, codes, "fixture@example.test", new PasswordResetLinks(""),
                    registrations, mock(IdentityRateLimiter.class)));
        }

        ThreadPoolTaskScheduler scheduler(String name) { return context.getBean(name, ThreadPoolTaskScheduler.class); }

        @Override public void close() {
            goPay.release.countDown();
            smtp.release.countDown();
            context.close();
        }
    }
}
