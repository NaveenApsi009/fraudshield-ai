package edu.classroom.fraud;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;
import static edu.classroom.fraud.Models.*;

@Component
public class RuleEngine {
    private final RuleSettings settings;

    public RuleEngine(RuleSettings settings) {
        this.settings = settings;
    }

    public RuleSettings settings() {
        return settings;
    }

    public List<Trigger> evaluate(Transaction payment, List<Transaction> existing) {
        return evaluate(payment, existing, this.settings);
    }

    public List<Trigger> evaluate(Transaction payment, List<Transaction> existing, RuleSettings active) {
        var time = payment.occurredAt();
        List<Transaction> history = existing.stream()
                .filter(p -> p.accountId().equals(payment.accountId()))
                .filter(p -> !p.occurredAt().isAfter(time))
                .sorted(Comparator.comparing(Transaction::occurredAt).reversed().thenComparing(Transaction::id))
                .toList();
        List<Trigger> triggers = new ArrayList<>();
        List<Transaction> recent = history.stream()
                .filter(p -> !p.occurredAt().isBefore(time.minus(active.velocityMinutes(), ChronoUnit.MINUTES)))
                .toList();
        if (recent.size() + 1 >= active.velocityAttempts()) {
            triggers.add(new Trigger(Rule.VELOCITY,
                    "%d attempts in %d minutes (threshold %d), including this payment.".formatted(
                            recent.size() + 1, active.velocityMinutes(), active.velocityAttempts()), ids(recent)));
        }

        List<Transaction> approved = history.stream().filter(p -> p.paymentStatus() == PaymentStatus.APPROVED).toList();
        List<Transaction> baseline = approved.stream()
                .filter(p -> !p.occurredAt().isBefore(time.minus(active.historyDays(), ChronoUnit.DAYS)))
                .toList();
        if (!baseline.isEmpty()
                && baseline.stream().noneMatch(p -> p.deviceId().equals(payment.deviceId()))
                && baseline.stream().noneMatch(p -> p.beneficiaryId().equals(payment.beneficiaryId()))) {
            triggers.add(new Trigger(Rule.NEW_DEVICE_BENEFICIARY,
                    "Device %s and beneficiary %s were both absent from %d approved payments in the prior %d days."
                            .formatted(payment.deviceId(), payment.beneficiaryId(), baseline.size(), active.historyDays()),
                    ids(baseline)));
        }
        if (baseline.size() >= active.largeMinHistory() && payment.amount().compareTo(active.largeMinAmount()) >= 0) {
            BigDecimal total = baseline.stream().map(Transaction::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal count = BigDecimal.valueOf(baseline.size());
            if (payment.amount().multiply(count).compareTo(total.multiply(active.largeMultiplier())) >= 0) {
                BigDecimal average = total.divide(count, 2, RoundingMode.HALF_UP);
                triggers.add(new Trigger(Rule.LARGE_TRANSFER,
                        "INR %s met the configured floor of INR %s and the %sx threshold against a mean of INR %s (%d approved payments)."
                                .formatted(payment.amount(), active.largeMinAmount(), active.largeMultiplier(), average, baseline.size()),
                        ids(baseline)));
            }
        }
        var repeat = approved.stream()
                .filter(p -> !p.occurredAt().isBefore(time.minus(active.repeatHours(), ChronoUnit.HOURS)))
                .filter(p -> p.amount().compareTo(payment.amount()) == 0 && p.beneficiaryId().equals(payment.beneficiaryId()))
                .findFirst();
        repeat.ifPresent(p -> triggers.add(new Trigger(Rule.REPEAT_PAYMENT,
                "Payment %s sent the same INR %s to %s within %d hours.".formatted(
                        p.id(), payment.amount(), payment.beneficiaryId(), active.repeatHours()), List.of(p.id()))));
        return List.copyOf(triggers);
    }

    private List<String> ids(List<Transaction> payments) {
        return payments.stream().map(Transaction::id).toList();
    }
}
