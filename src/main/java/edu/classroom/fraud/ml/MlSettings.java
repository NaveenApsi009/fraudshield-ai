package edu.classroom.fraud.ml;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("copilot.ml")
public record MlSettings(
        @DecimalMin("0.05") @DecimalMax("0.95") double reviewThreshold,
        @DecimalMin("0.10") @DecimalMax("0.99") double escalationThreshold,
        boolean autoFlagHighRisk,
        @DecimalMin("0.0") @DecimalMax("1.0") double lrWeight,
        @DecimalMin("0.0") @DecimalMax("1.0") double gbdtWeight,
        @DecimalMin("0.0") @DecimalMax("1.0") double iforestWeight
) {
    public static MlSettings defaults() {
        return new MlSettings(0.62, 0.82, true, 0.30, 0.55, 0.15);
    }
}

