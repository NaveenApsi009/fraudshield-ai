package edu.classroom.fraud;

import edu.classroom.fraud.ml.MlModels.*;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import static edu.classroom.fraud.Models.*;

@RestController
@RequestMapping("/api")
public class MlAndSystemController {
    private final InvestigationService service;

    public MlAndSystemController(InvestigationService service) {
        this.service = service;
    }

    @GetMapping("/ml/status")
    public ModelStatus mlStatus() {
        return service.mlStatus();
    }

    @PostMapping("/ml/retrain")
    public ModelStatus retrain() {
        return service.retrainMlFromReviews();
    }

    @PostMapping(value = "/ml/config", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ModelStatus updateMlConfig(@RequestBody MlConfigUpdate update) {
        return service.updateMlConfig(update);
    }

    @GetMapping("/rules")
    public RuleSettings getRules() {
        return service.getRules();
    }

    @PostMapping(value = "/rules", consumes = MediaType.APPLICATION_JSON_VALUE)
    public RuleSettings updateRules(@Valid @RequestBody RuleConfigUpdate update) {
        return service.updateRules(update);
    }

    @GetMapping("/analytics/overview")
    public AnalyticsOverview analyticsOverview() {
        return service.analyticsOverview();
    }

    @GetMapping("/analytics/network")
    public GraphView globalNetwork() {
        return service.globalNetwork();
    }

    @GetMapping("/system/health")
    public SystemHealth systemHealth() {
        return service.systemHealth();
    }
}

