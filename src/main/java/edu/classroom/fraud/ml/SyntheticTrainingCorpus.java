package edu.classroom.fraud.ml;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static edu.classroom.fraud.Models.*;

/**
 * Generates a realistic, causal 1,600-transaction labeled synthetic INR payment corpus
 * spanning legitimate retail/B2B operations, false-positive traps (legitimate repeat invoices),
 * card-testing bursts, account takeovers, mule device rings, and threshold structuring.
 */
public final class SyntheticTrainingCorpus {
    private SyntheticTrainingCorpus() {}

    public static List<MlModels.LabeledSample> generate(FeatureExtractor extractor, long seed) {
        Random rng = new Random(seed);
        Instant origin = Instant.parse("2026-08-01T08:00:00Z");

        List<Transaction> ledger = new ArrayList<>(1600);
        List<MlModels.LabeledSample> samples = new ArrayList<>(1600);

        int accountCount = 120;
        String[] homeDevices = new String[accountCount];
        String[] primaryBens = new String[accountCount];
        double[] baseAmounts = new double[accountCount];
        for (int a = 0; a < accountCount; a++) {
            homeDevices[a] = "CORP-DEV-" + (1000 + a);
            primaryBens[a] = "CORP-BEN-" + (2000 + a);
            baseAmounts[a] = 800.0 + rng.nextDouble() * 4200.0;
        }

        // Phase 1: Establish realistic 30-day account baselines (960 normal payments)
        Instant cursor = origin;
        int txSeq = 1;
        for (int i = 0; i < 960; i++) {
            int accIdx = i % accountCount;
            cursor = cursor.plus(12 + rng.nextInt(38), ChronoUnit.MINUTES);
            int daytimeHour = 6 + rng.nextInt(15);
            Instant ts = cursor.truncatedTo(ChronoUnit.DAYS).plus(daytimeHour, ChronoUnit.HOURS)
                    .plus(rng.nextInt(60), ChronoUnit.MINUTES);
            if (!ledger.isEmpty() && ts.isBefore(ledger.get(ledger.size() - 1).occurredAt())) {
                ts = ledger.get(ledger.size() - 1).occurredAt().plus(2 + rng.nextInt(15), ChronoUnit.MINUTES);
            }

            double amt = baseAmounts[accIdx] * (0.65 + rng.nextDouble() * 0.85);
            String ben = (rng.nextDouble() < 0.85) ? primaryBens[accIdx] : "CORP-UTILITY-" + rng.nextInt(12);
            PaymentStatus status = rng.nextDouble() < 0.96 ? PaymentStatus.APPROVED : PaymentStatus.DECLINED;

            var tx = new Transaction("CORPUS-" + txSeq++, "CORP-ACC-" + accIdx, homeDevices[accIdx], ben,
                    bd(amt), ts, status);
            double[] feats = extractor.extract(tx, ledger);
            ledger.add(tx);
            samples.add(new MlModels.LabeledSample(tx.id(), null, feats, 0, 1.0, "corpus-baseline"));
        }

        // Phase 2: Legitimate edge cases (repeat supplier invoices, authorized new beneficiary, B2B settlements)
        for (int i = 0; i < 240; i++) {
            int accIdx = rng.nextInt(accountCount);
            Instant last = ledger.get(ledger.size() - 1).occurredAt();
            Instant ts = last.plus(8 + rng.nextInt(25), ChronoUnit.MINUTES);
            String dev = homeDevices[accIdx];
            String ben = primaryBens[accIdx];
            double amt = baseAmounts[accIdx] * (0.8 + rng.nextDouble() * 0.4);

            if (i % 3 == 0) {
                // Legitimate repeat invoice on known device
                var prev = findLatestApprovedFor(ledger, "CORP-ACC-" + accIdx);
                if (prev != null) {
                    ben = prev.beneficiaryId();
                    amt = prev.amount().doubleValue();
                    ts = prev.occurredAt().plus(1 + rng.nextInt(6), ChronoUnit.HOURS);
                    if (ts.isBefore(last)) ts = last.plus(5, ChronoUnit.MINUTES);
                }
            } else if (i % 3 == 1) {
                // Legitimate new vendor on known device
                ben = "CORP-BEN-NEW-" + (5000 + i);
            } else {
                // Legitimate seasonal supplier payment (moderate 2.0x–3.1x elevation, known device + ben)
                amt = baseAmounts[accIdx] * (2.0 + rng.nextDouble() * 1.1);
            }

            int label = rng.nextDouble() < 0.02 ? 1 : 0; // slight realistic boundary ambiguity
            var tx = new Transaction("CORPUS-" + txSeq++, "CORP-ACC-" + accIdx, dev, ben,
                    bd(amt), ts, PaymentStatus.APPROVED);
            double[] feats = extractor.extract(tx, ledger);
            ledger.add(tx);
            samples.add(new MlModels.LabeledSample(tx.id(), null, feats, label, 1.0, "corpus-legit-edge"));
        }

        // Phase 3: Fraud attack archetypes (500 transactions across 5 real fraud typologies)
        for (int cluster = 0; cluster < 100; cluster++) {
            int archetype = cluster % 5;
            int accIdx = rng.nextInt(accountCount);
            Instant ts = ledger.get(ledger.size() - 1).occurredAt().plus(15 + rng.nextInt(30), ChronoUnit.MINUTES);

            if (archetype == 0) {
                // Card-testing velocity burst (4 declined + 1 approved breakthrough)
                String dev = rng.nextDouble() < 0.5 ? homeDevices[accIdx] : "CORP-DEV-ATK-" + cluster;
                String ben = "CORP-BEN-ATK-" + cluster;
                for (int k = 0; k < 5; k++) {
                    Instant attemptTs = ts.plus(k * 95L, ChronoUnit.SECONDS);
                    PaymentStatus st = (k < 4) ? PaymentStatus.DECLINED : PaymentStatus.APPROVED;
                    double amt = 350.0 + k * 75.0;
                    var tx = new Transaction("CORPUS-" + txSeq++, "CORP-ACC-" + accIdx, dev, ben,
                            bd(amt), attemptTs, st);
                    double[] feats = extractor.extract(tx, ledger);
                    ledger.add(tx);
                    int label = (k >= 3) ? 1 : 0; // early retries might look mild, burst >= 4 is fraud
                    samples.add(new MlModels.LabeledSample(tx.id(), null, feats, label, 1.0, "corpus-velocity"));
                }
            } else if (archetype == 1) {
                // Account Takeover (new device + new beneficiary; mix of off-hours high-value and daytime dual-novelty)
                boolean daytimeAto = (cluster % 2 == 1);
                for (int k = 0; k < 5; k++) {
                    int targetAcc = (accIdx + k * 7) % accountCount;
                    Instant atoTs = daytimeAto
                            ? ts.plus(k * 9L + 2, ChronoUnit.MINUTES)
                            : ts.truncatedTo(ChronoUnit.DAYS).plus(1 + rng.nextInt(3), ChronoUnit.HOURS)
                                    .plus(k * 7L + 1, ChronoUnit.MINUTES);
                    if (atoTs.isBefore(ts)) atoTs = ts.plus(k * 7L + 1, ChronoUnit.MINUTES);
                    String newDev = "CORP-DEV-ATO-" + cluster + "-" + k;
                    String newBen = "CORP-BEN-ATO-" + cluster + "-" + k;
                    double amt = daytimeAto
                            ? Math.max(2200.0, baseAmounts[targetAcc] * (2.0 + rng.nextDouble() * 2.5))
                            : Math.max(9500.0, baseAmounts[targetAcc] * (3.2 + rng.nextDouble() * 4.5));
                    var tx = new Transaction("CORPUS-" + txSeq++, "CORP-ACC-" + targetAcc, newDev, newBen,
                            bd(amt), atoTs, PaymentStatus.APPROVED);
                    double[] feats = extractor.extract(tx, ledger);
                    ledger.add(tx);
                    samples.add(new MlModels.LabeledSample(tx.id(), null, feats, 1, 1.0, "corpus-ato"));
                }
            } else if (archetype == 2) {
                // Mule device ring (same shared device across 5 accounts funneling to one collector)
                // Mix of thin-file fresh mule accounts and compromised existing accounts
                String muleDevice = "CORP-MULE-DEV-" + cluster;
                String collector = "CORP-MULE-COL-" + cluster;
                boolean thinFileRing = (cluster % 2 == 0);
                for (int k = 0; k < 5; k++) {
                    String targetAcc = thinFileRing
                            ? ("MULE-NEW-ACC-" + cluster + "-" + k)
                            : ("CORP-ACC-" + ((accIdx + k * 11) % accountCount));
                    Instant ringTs = ts.plus(k * 4L, ChronoUnit.MINUTES);
                    double amt = 4800.0 + rng.nextDouble() * 5100.0;
                    var tx = new Transaction("CORPUS-" + txSeq++, targetAcc, muleDevice, collector,
                            bd(amt), ringTs, PaymentStatus.APPROVED);
                    double[] feats = extractor.extract(tx, ledger);
                    ledger.add(tx);
                    int label = (k >= 1) ? 1 : 0; // once shared across >=2 accounts, clearly mule ring
                    samples.add(new MlModels.LabeledSample(tx.id(), null, feats, label, 1.0, "corpus-mule-ring"));
                }
            } else if (archetype == 3) {
                // Structuring / Smurfing just under 10,000 INR threshold across short intervals
                boolean thinFileSmurf = (cluster % 2 == 1);
                String smurfAcc = thinFileSmurf ? ("SMURF-ACC-" + cluster) : ("CORP-ACC-" + accIdx);
                String dev = "CORP-DEV-SMURF-" + cluster;
                String ben = "CORP-BEN-SMURF-" + cluster;
                for (int k = 0; k < 5; k++) {
                    Instant smurfTs = ts.plus(k * 18L, ChronoUnit.MINUTES);
                    double amt = 9400.0 + rng.nextDouble() * 575.0; // strictly < 10000
                    var tx = new Transaction("CORPUS-" + txSeq++, smurfAcc, dev, ben,
                            bd(amt), smurfTs, PaymentStatus.APPROVED);
                    double[] feats = extractor.extract(tx, ledger);
                    ledger.add(tx);
                    int label = (k >= 1) ? 1 : 0;
                    samples.add(new MlModels.LabeledSample(tx.id(), null, feats, label, 1.0, "corpus-structuring"));
                }
            } else {
                // High-value anomalous spike (both novel beneficiary and hijacked existing beneficiary >=4.5x spike)
                boolean sameEntitySpike = (cluster % 2 == 1);
                String ben = "CORP-BEN-SPIKE-" + cluster;
                for (int k = 0; k < 5; k++) {
                    int targetAcc = (accIdx + k * 5) % accountCount;
                    Instant spikeTs = ts.plus(k * 3L, ChronoUnit.MINUTES);
                    double amt = Math.max(12500.0, baseAmounts[targetAcc] * (4.5 + rng.nextDouble() * 5.0));
                    String dev = sameEntitySpike ? homeDevices[targetAcc]
                            : (k % 2 == 0 ? "CORP-DEV-SPK-" + cluster : homeDevices[targetAcc]);
                    String usedBen = sameEntitySpike ? primaryBens[targetAcc] : ben;
                    var tx = new Transaction("CORPUS-" + txSeq++, "CORP-ACC-" + targetAcc, dev, usedBen,
                            bd(amt), spikeTs, PaymentStatus.APPROVED);
                    double[] feats = extractor.extract(tx, ledger);
                    ledger.add(tx);
                    samples.add(new MlModels.LabeledSample(tx.id(), null, feats, 1, 1.0, "corpus-spike"));
                }
            }
        }
        return List.copyOf(samples);
    }

    private static Transaction findLatestApprovedFor(List<Transaction> ledger, String accountId) {
        for (int i = ledger.size() - 1; i >= 0; i--) {
            Transaction t = ledger.get(i);
            if (t.accountId().equals(accountId) && t.paymentStatus() == PaymentStatus.APPROVED) {
                return t;
            }
        }
        return null;
    }

    private static BigDecimal bd(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}

