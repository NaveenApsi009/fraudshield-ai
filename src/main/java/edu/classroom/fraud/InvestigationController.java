package edu.classroom.fraud;

import edu.classroom.fraud.ml.MlModels.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import static edu.classroom.fraud.Models.*;

@RestController
@RequestMapping("/api")
public class InvestigationController {
    private final InvestigationService service;

    public InvestigationController(InvestigationService service) {
        this.service = service;
    }

    @PostMapping(value = "/transactions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Submission> submit(@Valid @RequestBody Transaction payment, HttpServletRequest request) {
        var result = service.submit(payment, RequestBoundary.id(request));
        return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
    }

    @PostMapping(value = "/transactions/score", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ScoredTransaction scoreOnly(@Valid @RequestBody Transaction payment) {
        return service.scoreOnly(payment);
    }

    @PostMapping(value = "/transactions/batch", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BatchSubmissionResult submitBatch(@Valid @RequestBody BatchTransactionRequest requestBody,
                                             HttpServletRequest request) {
        return service.submitBatch(requestBody.transactions(), RequestBoundary.id(request));
    }

    @PostMapping(value = "/transactions/simulate/{scenario}")
    public SimulationResponse simulate(@PathVariable String scenario,
                                         @RequestBody(required = false) SimulationRequest body,
                                         HttpServletRequest request) {
        boolean ingest = body == null || body.ingest();
        return service.simulateScenario(scenario, ingest, RequestBoundary.id(request));
    }

    @GetMapping("/transactions")
    public List<ScoredTransaction> transactions(@RequestParam(name = "q", required = false) String query,
                                                @RequestParam(name = "band", required = false) DecisionBand band) {
        return service.transactions(query, band);
    }

    @GetMapping("/alerts")
    public List<AlertRow> alerts(@RequestParam(name = "status", required = false) CaseStatus status,
                                 @RequestParam(name = "rule", required = false) Rule rule,
                                 @RequestParam(name = "q", required = false) String query,
                                 @RequestParam(name = "band", required = false) DecisionBand band,
                                 @RequestParam(name = "minRisk", required = false) Integer minRisk) {
        return service.alerts(status, rule, query, band, minRisk);
    }

    @GetMapping(value = "/alerts/export.csv", produces = "text/csv")
    public ResponseEntity<String> exportCsv(@RequestParam(name = "status", required = false) CaseStatus status,
                                            @RequestParam(name = "rule", required = false) Rule rule) {
        String csv = service.exportAlertsCsv(status, rule);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"fraud-alerts-export.csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
                .body(csv);
    }

    @GetMapping("/cases/{caseId}")
    public CaseView detail(@PathVariable String caseId) {
        return service.detail(caseId);
    }

    @GetMapping("/cases/{caseId}/graph")
    public GraphView graph(@PathVariable String caseId) {
        return service.caseGraph(caseId);
    }

    @GetMapping("/cases/{caseId}/report")
    public CaseReport report(@PathVariable String caseId) {
        return service.caseReport(caseId);
    }

    @PostMapping(value = "/cases/{caseId}/questions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CopilotAnswer ask(@PathVariable String caseId, @Valid @RequestBody Question input,
                             HttpServletRequest request) {
        return service.ask(caseId, input, RequestBoundary.id(request));
    }

    @PostMapping(value = "/cases/{caseId}/notes", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public CaseNote note(@PathVariable String caseId, @Valid @RequestBody NoteInput input, HttpServletRequest request) {
        return service.addNote(caseId, input, RequestBoundary.id(request));
    }

    @PostMapping(value = "/cases/{caseId}/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ReviewDecision review(@PathVariable String caseId, @Valid @RequestBody ReviewInput input,
                                 HttpServletRequest request) {
        return service.review(caseId, input, RequestBoundary.id(request));
    }

    @GetMapping("/cases/{caseId}/audit")
    public List<AuditEvent> audit(@PathVariable String caseId) {
        return service.audit(caseId);
    }

    @GetMapping("/cases/{caseId}/audit/verify")
    public AuditVerification verifyAudit(@PathVariable String caseId) {
        return service.verifyAuditChain(caseId);
    }
}
