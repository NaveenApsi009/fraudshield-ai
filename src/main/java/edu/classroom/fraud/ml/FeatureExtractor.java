package edu.classroom.fraud.ml;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;
import static edu.classroom.fraud.Models.*;

/**
 * Extracts 18 strictly causal point-in-time behavioral, statistical, and graph features
 * from a payment transaction and its prior ledger history.
 */
@Component
public class FeatureExtractor {
    public static final int FEATURE_COUNT = 18;

    public static final List<String> FEATURE_NAMES = List.of(
            "log_amount",
            "amount_to_mean_ratio",
            "amount_z_score",
            "velocity_10m",
            "velocity_1h",
            "velocity_24h",
            "decline_ratio_24h",
            "is_new_device",
            "is_new_beneficiary",
            "new_device_and_beneficiary",
            "repeat_24h_exact",
            "device_shared_accounts",
            "beneficiary_fan_in_accounts",
            "burst_recency",
            "off_hours_risk",
            "structuring_proximity",
            "account_maturity_log",
            "decline_then_approve"
    );

    public static final List<String> FEATURE_LABELS = List.of(
            "Log Payment Amount (INR)",
            "Amount vs. 30d Mean Ratio",
            "Amount Z-Score Deviation",
            "10-Min Account Velocity",
            "1-Hour Account Velocity",
            "24-Hour Account Velocity",
            "24h Decline Rate",
            "Unrecognized Device",
            "New Beneficiary",
            "Dual Novelty (Device + Payee)",
            "24h Exact Repeat Count",
            "Device Cross-Account Sharing",
            "Beneficiary Account Fan-In",
            "Burst Inter-Attempt Recency",
            "Off-Hours Window Risk",
            "Threshold Structuring Proximity",
            "Account History Maturity",
            "Decline-then-Approve Sequence"
    );

    public double[] extract(Transaction tx, List<Transaction> ledger) {
        Instant time = tx.occurredAt();
        double amt = tx.amount().doubleValue();

        List<Transaction> priorAll = new ArrayList<>();
        List<Transaction> accountPrior = new ArrayList<>();
        List<Transaction> approved30d = new ArrayList<>();
        Set<String> deviceOtherAccounts30d = new HashSet<>();
        Set<String> beneficiaryOtherAccounts30d = new HashSet<>();

        Instant cutoff30d = time.minus(30, ChronoUnit.DAYS);
        Instant cutoff24h = time.minus(24, ChronoUnit.HOURS);
        Instant cutoff1h = time.minus(60, ChronoUnit.MINUTES);
        Instant cutoff30m = time.minus(30, ChronoUnit.MINUTES);
        Instant cutoff10m = time.minus(10, ChronoUnit.MINUTES);

        Transaction latestAccountTx = null;
        int vel10m = 1;
        int vel1h = 1;
        int vel24h = 1;
        int declined24h = tx.paymentStatus() == PaymentStatus.DECLINED ? 1 : 0;
        int declined30m = 0;
        int repeat24h = 0;

        for (Transaction p : ledger) {
            if (p.id().equals(tx.id()) || p.occurredAt().isAfter(time)) {
                continue;
            }
            priorAll.add(p);
            boolean within30d = !p.occurredAt().isBefore(cutoff30d);

            if (within30d && !p.accountId().equals(tx.accountId())) {
                if (p.deviceId().equals(tx.deviceId())) {
                    deviceOtherAccounts30d.add(p.accountId());
                }
                if (p.beneficiaryId().equals(tx.beneficiaryId())) {
                    beneficiaryOtherAccounts30d.add(p.accountId());
                }
            }

            if (p.accountId().equals(tx.accountId())) {
                accountPrior.add(p);
                if (latestAccountTx == null || p.occurredAt().isAfter(latestAccountTx.occurredAt())) {
                    latestAccountTx = p;
                }
                if (!p.occurredAt().isBefore(cutoff10m)) vel10m++;
                if (!p.occurredAt().isBefore(cutoff1h)) vel1h++;
                if (!p.occurredAt().isBefore(cutoff24h)) {
                    vel24h++;
                    if (p.paymentStatus() == PaymentStatus.DECLINED) {
                        declined24h++;
                    }
                    if (p.paymentStatus() == PaymentStatus.APPROVED
                            && p.beneficiaryId().equals(tx.beneficiaryId())
                            && p.amount().compareTo(tx.amount()) == 0) {
                        repeat24h++;
                    }
                }
                if (!p.occurredAt().isBefore(cutoff30m) && p.paymentStatus() == PaymentStatus.DECLINED) {
                    declined30m++;
                }
                if (within30d && p.paymentStatus() == PaymentStatus.APPROVED) {
                    approved30d.add(p);
                }
            }
        }

        double mean = 0.0;
        double std = 0.0;
        boolean knownDevice = false;
        boolean knownBeneficiary = false;
        if (!approved30d.isEmpty()) {
            double sum = 0.0;
            for (Transaction p : approved30d) {
                sum += p.amount().doubleValue();
                if (p.deviceId().equals(tx.deviceId())) knownDevice = true;
                if (p.beneficiaryId().equals(tx.beneficiaryId())) knownBeneficiary = true;
            }
            mean = sum / approved30d.size();
            if (approved30d.size() >= 2) {
                double sq = 0.0;
                for (Transaction p : approved30d) {
                    double diff = p.amount().doubleValue() - mean;
                    sq += diff * diff;
                }
                std = Math.sqrt(sq / approved30d.size());
            }
        }

        double logAmount = Math.log1p(Math.max(0.0, amt));
        double amountToMeanRatio = approved30d.isEmpty() ? 1.0 : Math.min(25.0, amt / (mean + 1.0));
        double amountZScore = approved30d.size() < 2 ? 0.0 : clamp((amt - mean) / Math.max(std, 250.0), -5.0, 15.0);
        double declineRatio24h = (double) declined24h / vel24h;
        double isNewDevice = (!approved30d.isEmpty() && !knownDevice) ? 1.0 : 0.0;
        double isNewBeneficiary = (!approved30d.isEmpty() && !knownBeneficiary) ? 1.0 : 0.0;
        double dualNovelty = isNewDevice * isNewBeneficiary;

        double burstRecency = 0.0;
        if (latestAccountTx != null) {
            double hoursGap = Math.max(0.0, Duration.between(latestAccountTx.occurredAt(), time).toSeconds() / 3600.0);
            burstRecency = Math.exp(-hoursGap / 1.5);
        }

        int utcHour = time.atZone(ZoneOffset.UTC).getHour();
        double offHoursRisk = (utcHour <= 4 || utcHour >= 22) ? 1.0 : (utcHour == 5 || utcHour == 21 ? 0.5 : 0.0);

        double structuringProximity = 0.0;
        if (amt >= 8500.0 && amt < 10000.0) {
            structuringProximity = (amt - 8500.0) / 1500.0;
        } else if (amt >= 45000.0 && amt < 50000.0) {
            structuringProximity = (amt - 45000.0) / 5000.0;
        }

        double accountMaturityLog = Math.log1p(approved30d.size());
        double declineThenApprove = (tx.paymentStatus() == PaymentStatus.APPROVED && declined30m >= 2) ? 1.0 : 0.0;

        return new double[]{
                logAmount,
                amountToMeanRatio,
                amountZScore,
                vel10m,
                vel1h,
                vel24h,
                declineRatio24h,
                isNewDevice,
                isNewBeneficiary,
                dualNovelty,
                repeat24h,
                deviceOtherAccounts30d.size(),
                beneficiaryOtherAccounts30d.size(),
                burstRecency,
                offHoursRisk,
                structuringProximity,
                accountMaturityLog,
                declineThenApprove
        };
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}

