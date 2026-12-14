package edu.classroom.fraud;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;
import static edu.classroom.fraud.Models.*;

/**
 * Builds tripartite entity relationship graphs (Account <-> Device <-> Beneficiary)
 * to surface mule device rings, shared collectors, and cross-account linkages.
 */
@Component
public class GraphRiskAnalyzer {

    public GraphView caseGraph(Transaction focalTx, List<Transaction> allPayments, List<InvestigationCase> cases) {
        Map<String, String> txToCase = indexFlaggedTx(cases);
        Instant cutoff = focalTx.occurredAt().minus(30, ChronoUnit.DAYS);
        List<Transaction> window = allPayments.stream()
                .filter(p -> !p.occurredAt().isAfter(focalTx.occurredAt()) && !p.occurredAt().isBefore(cutoff))
                .toList();

        Set<String> sharedDeviceAccounts = new HashSet<>();
        Set<String> beneficiaryFanInAccounts = new HashSet<>();
        Set<String> accountDevices = new HashSet<>();
        Set<String> connectedCaseIds = new LinkedHashSet<>();

        List<Transaction> relevant = new ArrayList<>();
        for (Transaction p : window) {
            boolean sameAcc = p.accountId().equals(focalTx.accountId());
            boolean sameDev = p.deviceId().equals(focalTx.deviceId());
            boolean sameBen = p.beneficiaryId().equals(focalTx.beneficiaryId());
            if (sameAcc || sameDev || sameBen) {
                relevant.add(p);
                if (sameAcc) accountDevices.add(p.deviceId());
                if (sameDev && !sameAcc) sharedDeviceAccounts.add(p.accountId());
                if (sameBen && !sameAcc) beneficiaryFanInAccounts.add(p.accountId());
                String cid = txToCase.get(p.id());
                if (cid != null && !cid.equals("CASE-" + focalTx.id())) {
                    connectedCaseIds.add(cid);
                }
            }
        }
        if (!relevant.contains(focalTx)) relevant.add(focalTx);

        return buildGraph(relevant, focalTx, txToCase, sharedDeviceAccounts.size(),
                beneficiaryFanInAccounts.size(), accountDevices.size(), List.copyOf(connectedCaseIds));
    }

    public GraphView globalNetwork(List<Transaction> allPayments, List<InvestigationCase> cases) {
        Map<String, String> txToCase = indexFlaggedTx(cases);
        // Focus on the most recent 120 transactions for responsive network rendering
        List<Transaction> recent = allPayments.stream()
                .sorted(Comparator.comparing(Transaction::occurredAt).reversed())
                .limit(120)
                .toList();
        return buildGraph(recent, null, txToCase, 0, 0, 0, List.of());
    }

    private GraphView buildGraph(List<Transaction> txs, Transaction focalTx, Map<String, String> txToCase,
                                 int sharedDevCount, int benFanInCount, int accDevCount, List<String> connectedCases) {
        Map<String, Set<String>> nodeNeighbors = new HashMap<>();
        Set<String> flaggedNodes = new HashSet<>();

        record EdgeKey(String src, String dst, String rel) {}
        Map<EdgeKey, Integer> edgeCounts = new LinkedHashMap<>();
        Map<EdgeKey, BigDecimal> edgeAmounts = new HashMap<>();
        Set<EdgeKey> anomalousEdges = new HashSet<>();

        for (Transaction tx : txs) {
            String accId = "ACC:" + tx.accountId();
            String devId = "DEV:" + tx.deviceId();
            String benId = "BEN:" + tx.beneficiaryId();

            nodeNeighbors.computeIfAbsent(accId, k -> new HashSet<>()).add(devId);
            nodeNeighbors.computeIfAbsent(devId, k -> new HashSet<>()).add(accId);
            nodeNeighbors.computeIfAbsent(accId, k -> new HashSet<>()).add(benId);
            nodeNeighbors.computeIfAbsent(benId, k -> new HashSet<>()).add(accId);

            boolean isFlagged = txToCase.containsKey(tx.id()) || (focalTx != null && tx.id().equals(focalTx.id()));
            if (isFlagged) {
                flaggedNodes.add(accId);
                flaggedNodes.add(devId);
                flaggedNodes.add(benId);
            }

            EdgeKey eDev = new EdgeKey(accId, devId, "USES_DEVICE");
            EdgeKey eBen = new EdgeKey(accId, benId, "PAYS_BENEFICIARY");
            for (EdgeKey key : List.of(eDev, eBen)) {
                edgeCounts.merge(key, 1, Integer::sum);
                edgeAmounts.merge(key, tx.amount(), BigDecimal::add);
                if (isFlagged) anomalousEdges.add(key);
            }
        }

        String focalAcc = focalTx != null ? "ACC:" + focalTx.accountId() : null;
        String focalDev = focalTx != null ? "DEV:" + focalTx.deviceId() : null;
        String focalBen = focalTx != null ? "BEN:" + focalTx.beneficiaryId() : null;

        List<GraphNode> nodes = new ArrayList<>();
        for (var entry : nodeNeighbors.entrySet()) {
            String id = entry.getKey();
            int split = id.indexOf(':');
            String prefix = id.substring(0, split);
            String rawLabel = id.substring(split + 1);
            String type = switch (prefix) {
                case "ACC" -> "ACCOUNT";
                case "DEV" -> "DEVICE";
                default -> "BENEFICIARY";
            };
            boolean focal = id.equals(focalAcc) || id.equals(focalDev) || id.equals(focalBen);
            nodes.add(new GraphNode(id, rawLabel, type, entry.getValue().size(), flaggedNodes.contains(id), focal));
        }
        nodes.sort(Comparator.comparing(GraphNode::focal).reversed()
                .thenComparing(Comparator.comparingInt(GraphNode::degree).reversed())
                .thenComparing(GraphNode::id));
        if (nodes.size() > 60) {
            Set<String> kept = new HashSet<>();
            nodes.stream().limit(60).forEach(n -> kept.add(n.id()));
            nodes = nodes.stream().filter(n -> kept.contains(n.id())).toList();
            edgeCounts.keySet().removeIf(k -> !kept.contains(k.src()) || !kept.contains(k.dst()));
        }

        List<GraphEdge> edges = new ArrayList<>();
        for (var entry : edgeCounts.entrySet()) {
            EdgeKey k = entry.getKey();
            edges.add(new GraphEdge(k.src(), k.dst(), k.rel(), entry.getValue(),
                    edgeAmounts.getOrDefault(k, BigDecimal.ZERO), anomalousEdges.contains(k)));
        }

        String clusterRisk = (sharedDevCount >= 2 || benFanInCount >= 3) ? "RING_SUSPECT"
                : (sharedDevCount >= 1 || benFanInCount >= 1 || accDevCount >= 3) ? "MODERATE_LINKAGE"
                : "ISOLATED";

        return new GraphView(nodes, edges, new NetworkSummary(
                sharedDevCount, benFanInCount, accDevCount, nodes.size(), clusterRisk, connectedCases));
    }

    private static Map<String, String> indexFlaggedTx(List<InvestigationCase> cases) {
        Map<String, String> map = new HashMap<>();
        for (InvestigationCase c : cases) {
            map.put(c.alert().transactionId(), c.id());
        }
        return map;
    }
}

