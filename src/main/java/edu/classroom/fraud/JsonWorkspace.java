package edu.classroom.fraud;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.classroom.fraud.ml.MlSettings;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Repository;
import static edu.classroom.fraud.Models.*;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

@Repository
public class JsonWorkspace implements AutoCloseable {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Snapshot(
            int version,
            List<Transaction> payments,
            List<InvestigationCase> cases,
            List<AuditEvent> audit,
            RuleSettings customRules,
            MlSettings customMl
    ) {
        public Snapshot {
            if (version != 1 && version != 2) {
                throw new IllegalArgumentException("Unsupported workspace schema version: " + version);
            }
            payments = payments == null ? List.of() : List.copyOf(payments);
            cases = cases == null ? List.of() : List.copyOf(cases);
            audit = audit == null ? List.of() : List.copyOf(audit);
        }

        public Snapshot(int version, List<Transaction> payments, List<InvestigationCase> cases, List<AuditEvent> audit) {
            this(version, payments, cases, audit, null, null);
        }
    }

    private record Seed(List<Transaction> payments, Map<String, CaseNote> notes) {}

    private final ObjectMapper json;
    private final Path file;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private volatile Snapshot snapshot;

    public JsonWorkspace(ObjectMapper json, RuleEngine rules, @Value("${copilot.data-file}") String path)
            throws IOException {
        this.json = json;
        file = Path.of(path).toAbsolutePath().normalize();
        Files.createDirectories(file.getParent());
        lockChannel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"), CREATE, WRITE);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("Workspace is already in use: " + file);
            if (Files.exists(file)) {
                snapshot = json.readValue(file.toFile(), Snapshot.class);
            } else {
                snapshot = seed(rules);
                persist(snapshot);
            }
        } catch (IOException | RuntimeException failure) {
            lockChannel.close();
            throw failure;
        }
    }

    public Snapshot read() {
        return snapshot;
    }

    public synchronized void update(UnaryOperator<Snapshot> change) {
        Snapshot next = change.apply(snapshot);
        if (next == snapshot) return;
        try {
            persist(next);
            snapshot = next;
        } catch (IOException failure) {
            throw new StorageException(failure);
        }
    }

    public String workspacePath() {
        return file.toString();
    }

    public long workspaceSizeBytes() {
        try {
            return Files.exists(file) ? Files.size(file) : 0L;
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private void persist(Snapshot next) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), "workspace-", ".tmp");
        try {
            json.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), next);
            try (FileChannel channel = FileChannel.open(temp, WRITE)) {
                channel.force(true);
            }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private Snapshot seed(RuleEngine rules) throws IOException {
        Seed seed;
        try (var stream = new ClassPathResource("seed/workspace-seed.json").getInputStream()) {
            seed = json.readValue(stream, Seed.class);
        }
        var payments = new ArrayList<Transaction>();
        var cases = new ArrayList<InvestigationCase>();
        var audit = new ArrayList<AuditEvent>();
        for (Transaction payment : seed.payments()) {
            var triggers = rules.evaluate(payment, payments);
            payments.add(payment);
            if (!triggers.isEmpty()) {
                InvestigationCase item = newCase(payment, triggers, payment.occurredAt());
                var note = seed.notes().get(payment.id());
                if (note != null) {
                    item = new InvestigationCase(item.id(), item.alert(), item.status(), List.of(note), List.of());
                }
                cases.add(item);
                audit.add(chainedEvent(audit, item.id(), EventType.ALERT_CREATED, payment.occurredAt(), "Rules engine",
                        "Synthetic payment " + payment.id() + " flagged.", null, List.of(), null, null));
                if (note != null) {
                    audit.add(chainedEvent(audit, item.id(), EventType.NOTE_ADDED, note.recordedAt(), note.author(),
                            "Added note " + note.id() + ".", null, List.of(), null, null));
                }
            }
        }
        return new Snapshot(1, payments, cases, audit);
    }

    static InvestigationCase newCase(Transaction payment, List<Trigger> triggers, Instant createdAt) {
        var alert = new FraudAlert("ALT-" + payment.id(), payment.id(), createdAt, triggers);
        return new InvestigationCase("CASE-" + payment.id(), alert, CaseStatus.OPEN, List.of(), List.of());
    }

    static AuditEvent event(String id, EventType type, Instant time, String actor, String detail, String requestId) {
        return new AuditEvent(id, type, time, actor, detail, requestId, List.of(), null, null);
    }

    static AuditEvent chainedEvent(List<AuditEvent> existingAudit, String caseId, EventType type, Instant time,
                                   String actor, String detail, String requestId, List<String> cited,
                                   Long retrievalMicros, Long generationMicros) {
        String prevHash = "GENESIS";
        for (int i = existingAudit.size() - 1; i >= 0; i--) {
            AuditEvent candidate = existingAudit.get(i);
            if (candidate.caseId().equals(caseId)) {
                prevHash = candidate.eventHash() != null ? candidate.eventHash() : computeEventHash(candidate, "GENESIS");
                break;
            }
        }
        AuditEvent base = new AuditEvent(caseId, type, time, actor, detail, requestId, cited, retrievalMicros, generationMicros, null, prevHash);
        String hash = computeEventHash(base, prevHash);
        return new AuditEvent(caseId, type, time, actor, detail, requestId, cited, retrievalMicros, generationMicros, hash, prevHash);
    }

    static String computeEventHash(AuditEvent e, String prevHash) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String payload = String.join("|",
                    Objects.toString(e.caseId(), ""),
                    Objects.toString(e.type(), ""),
                    Objects.toString(e.recordedAt(), ""),
                    Objects.toString(e.actor(), ""),
                    Objects.toString(e.detail(), ""),
                    Objects.toString(e.requestId(), ""),
                    String.join(",", e.citedSourceIds() == null ? List.of() : e.citedSourceIds()),
                    Objects.toString(prevHash, "GENESIS")
            );
            byte[] digest = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override
    @PreDestroy
    public void close() throws IOException {
        if (lockChannel.isOpen()) {
            try {
                lock.release();
            } finally {
                lockChannel.close();
            }
        }
    }

    public static class StorageException extends RuntimeException {
        StorageException(IOException cause) {
            super("Unable to persist the local workspace.", cause);
        }
    }
}
