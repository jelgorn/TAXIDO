package eu.taxido.backend.pricing.application;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Capacity;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit;
import eu.taxido.backend.pricing.repository.GoogleUsageRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class GoogleUsageBudget {
    public enum RoutePurpose { OWNED, PUBLIC, DEMO }

    public static final class Exhausted extends RuntimeException {
        public Exhausted() { super("Google usage limit reached"); }
    }
    public static final class PolicyMismatch extends RuntimeException {
        public PolicyMismatch() { super("Google usage policy mismatch"); }
    }

    private final GoogleUsageSettings settings;
    private final GoogleUsageRepository repository;
    private final GoogleUsageTelemetry telemetry;

    public GoogleUsageBudget(GoogleUsageSettings settings, GoogleUsageRepository repository, GoogleUsageTelemetry telemetry) {
        this.settings = settings;
        this.repository = repository;
        this.telemetry = telemetry;
    }

    public boolean routesConfigured() { return settings.configured() && settings.routes().valid(); }
    public boolean matrixConfigured() { return settings.configured() && settings.matrix().valid(); }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 3)
    public void reserveRoute(RoutePurpose purpose) {
        if (!routesConfigured()) throw new IllegalStateException("Google Routes usage policy is disabled or missing");
        var policy = settings.routes();
        repository.boundLockWait();
        reserve(Unit.ROUTES_HTTP_ATTEMPT, purpose.name(), 1, policy.dailyLimit(), policy.monthlyLimit(),
                policy.dailyLimit() - policy.dailyOwnedReserve(), policy.monthlyLimit() - policy.monthlyOwnedReserve());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserveMatrix(int elements) {
        if (!matrixConfigured()) throw new IllegalStateException("Google Matrix usage policy is disabled or missing");
        var policy = settings.matrix();
        reserve(Unit.MATRIX_ELEMENT, "DISPATCH", elements, policy.dailyElementLimit(), policy.monthlyElementLimit(), 0, 0);
    }

    private void reserve(Unit unit, String purpose, long units, long daily, long monthly, long dailyNonowned, long monthlyNonowned) {
        try {
            repository.reserve(settings.billingScope(), unit.name(), purpose, units, daily, monthly, dailyNonowned, monthlyNonowned);
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql) {
                if ("P4801".equals(sql.getSQLState())) throw new Exhausted();
                if ("P4802".equals(sql.getSQLState())) throw new PolicyMismatch();
            }
            throw failure;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { telemetry.reserved(unit, units); }
        });
    }

    @Scheduled(fixedDelay=30_000,initialDelay=30_000)
    public void refreshCapacity() {
        if (!routesConfigured() && !matrixConfigured()) return;
        try {
            var current = repository.current(settings.billingScope());
            var rows = new ArrayList<Capacity>();
            if (routesConfigured()) {
                var routes = settings.routes();
                addCapacity(rows,current,Unit.ROUTES_HTTP_ATTEMPT,"DAY",routes.dailyLimit(),routes.dailyOwnedReserve());
                addCapacity(rows,current,Unit.ROUTES_HTTP_ATTEMPT,"MONTH",routes.monthlyLimit(),routes.monthlyOwnedReserve());
            }
            if (matrixConfigured()) {
                var matrix = settings.matrix();
                addCapacity(rows,current,Unit.MATRIX_ELEMENT,"DAY",matrix.dailyElementLimit(),0);
                addCapacity(rows,current,Unit.MATRIX_ELEMENT,"MONTH",matrix.monthlyElementLimit(),0);
            }
            telemetry.capacity(rows);
        } catch (DataAccessException unavailable) {
            telemetry.capacity(List.of());
        }
    }

    private void addCapacity(List<Capacity> rows, List<GoogleUsageRepository.Usage> current,
            Unit unit, String period, long limit, long reserve) {
        var stored = current.stream().filter(row -> row.unit().equals(unit.name()) && row.period().equals(period)).findFirst();
        rows.add(new Capacity(unit,period,"total",stored.map(GoogleUsageRepository.Usage::reserved).orElse(0L),
                stored.map(GoogleUsageRepository.Usage::limit).orElse(limit)));
        if (unit == Unit.ROUTES_HTTP_ATTEMPT) {
            rows.add(new Capacity(unit,period,"nonowned",stored.map(GoogleUsageRepository.Usage::nonowned).orElse(0L),
                    stored.map(GoogleUsageRepository.Usage::nonownedLimit).orElse(limit-reserve)));
        }
    }
}
