package edu.classroom.fraud;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static edu.classroom.fraud.Models.*;
import static org.assertj.core.api.Assertions.assertThat;

class RuleEngineTest {
    private final RuleEngine rules = new RuleEngine(new RuleSettings(5, 10, 30, 3,
            new BigDecimal("10000"), new BigDecimal("3"), 24));
    private final Instant now = Instant.parse("2026-10-12T10:00:00Z");

    @Test
    void fifthAttemptIncludesTheExactTenMinuteBoundary() {
        var history = List.of(payment("a", -600), payment("b", -500), payment("c", -400), payment("d", -300),
                payment("future", 1), new Transaction("other", "OTHER", "D", "B", BigDecimal.ONE, now, PaymentStatus.DECLINED));
        var result = rules.evaluate(payment("new", 0), history);
        assertThat(result).extracting(Trigger::rule).containsExactly(Rule.VELOCITY);
        assertThat(result.get(0).transactionIds()).containsExactly("d", "c", "b", "a");
        assertThat(rules.evaluate(payment("new", 1), history.subList(0, 4))).isEmpty();
    }

    @Test
    void amountFloorAndExactMultiplierAreInclusive() {
        var historical = List.of(approved("a", -300_000, "3000"), approved("b", -200_000, "3500"),
                approved("c", -100_000, "3500"));
        assertThat(rules.evaluate(approved("new", 0, "9999.99"), historical)).isEmpty();
        assertThat(rules.evaluate(approved("new", 0, "10000"), historical))
                .extracting(Trigger::rule).containsExactly(Rule.LARGE_TRANSFER);
        assertThat(rules.evaluate(approved("new", 0, "10000"), historical.subList(0, 2))).isEmpty();
    }

    @Test
    void coldStartNeedsHistoryAndRepeatUsesExactCurrencyValue() {
        assertThat(rules.evaluate(approved("new", 0, "50.00"), List.of())).isEmpty();
        assertThat(rules.evaluate(approved("new", 0, "50.00"), List.of(approved("old", -86400, "50"))))
                .extracting(Trigger::rule).containsExactly(Rule.REPEAT_PAYMENT);
        assertThat(rules.evaluate(approved("new", 0, "50"), List.of(approved("old", -86401, "50")))).isEmpty();
    }

    private Transaction payment(String id, long seconds) {
        return new Transaction(id, "A", "D", "B", BigDecimal.ONE, now.plusSeconds(seconds), PaymentStatus.DECLINED);
    }

    private Transaction approved(String id, long seconds, String amount) {
        return new Transaction(id, "A", "D", "B", new BigDecimal(amount), now.plusSeconds(seconds), PaymentStatus.APPROVED);
    }
}
