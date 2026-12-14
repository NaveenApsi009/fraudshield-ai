package edu.classroom.fraud;

import java.math.BigDecimal;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("copilot.rules")
public record RuleSettings(@Min(2) int velocityAttempts, @Min(1) int velocityMinutes,
                           @Min(1) int historyDays, @Min(1) int largeMinHistory,
                           @NotNull @DecimalMin("0.01") BigDecimal largeMinAmount,
                           @NotNull @DecimalMin(value = "1", inclusive = false) BigDecimal largeMultiplier,
                           @Min(1) int repeatHours) {}
