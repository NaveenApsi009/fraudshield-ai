# FraudShield AI — Production Payment Fraud Risk & Analyst Copilot

FraudShield AI is an enterprise-ready single-process payment fraud investigation, real-time ML scoring, entity link graph, and grounded analyst copilot platform built with **Java 17+ / Spring Boot 3.5 / Spring MVC / Spring Boot Actuator / Jackson / Pure-Java ML Ensemble / HTML-CSS-SVG-JS**.

## Key Production & ML Capabilities

- **Dual-Model + Anomaly ML Ensemble (`edu.classroom.fraud.ml`)**
  - **18 Point-in-Time Causal Features (`FeatureExtractor`)**: log amount, 30d mean ratio, z-score deviation, 10m/1h/24h velocity, 24h decline rate, device/beneficiary novelty, dual novelty interaction, 24h exact repeat count, cross-account device sharing, beneficiary fan-in, burst recency, off-hours risk, threshold structuring proximity (below ₹10,000 / ₹50,000), account maturity, and decline-to-approve breakthrough.
  - **L2-Regularized Logistic Regression**: z-score standardized with class-balanced momentum gradient descent and exact additive log-odds feature attributions.
  - **Second-Order Gradient Boosted Decision Trees (48x3 GBDT)**: binary log-loss gradient boosting with Newton-Raphson leaf steps and exact Saabas path-based feature attributions.
  - **Isolation Forest (64 trees)**: semi-supervised novelty detector with normal-baseline envelope bounds to surface out-of-distribution zero-day anomalies.
  - **Hold-Out Validation & Live Feedback Retraining**: evaluates ROC-AUC, PR-AUC, F1, Precision, Recall, Brier Score, ROC/PR curves, and confusion matrix; supports live retraining from analyst case dispositions (`ESCALATED` = fraud, `CLOSED` = legitimate) and dynamic threshold/weight tuning via `/api/ml/retrain` and `/api/ml/config`.
- **Hybrid Deterministic Rules + ML Anomaly Detection**: combines configurable rules (`VELOCITY`, `NEW_DEVICE_BENEFICIARY`, `LARGE_TRANSFER`, `REPEAT_PAYMENT`) with `ML_ANOMALY` detection to catch subtle structuring and mule-ring fraud that bypasses static rule thresholds.
- **Tripartite Entity Link Graph (`GraphRiskAnalyzer`)**: builds 30-day Account ↔ Device ↔ Beneficiary ego networks and global ring clusters (`ISOLATED`, `MODERATE_LINKAGE`, `RING_SUSPECT`).
- **Grounded AI Investigation Copilot (`CopilotService`)**: BM25-IDF weighted hybrid retrieval + domain synonym expansion across rules, SOP runbooks, ML risk drivers, graph summaries, and strictly case-scoped analyst notes with citation validation.
- **Tamper-Evident SHA-256 Audit Hash Chain**: cryptographically chains every audit event (`previousHash` → `eventHash`) per case and exposes `GET /api/cases/{caseId}/audit/verify`.
- **Security & Observability (`RequestBoundary` + Actuator)**: request tracing (`X-Request-ID`), strict CSP (`default-src 'self'`), same-origin enforcement, token-bucket rate limiting (`429` + `X-RateLimit-Remaining`), optional API key auth (`copilot.security.api-key`), `/api/system/health`, and `/actuator/health`.
- **Production Operations Console (`src/main/resources/static`)**: light/dark SOC themes, interactive SVG risk gauges, SHAP-style feature attribution bars, ROC/PR curves, confusion matrix, 3-column entity link graph, batch & attack simulator, CSV export, and Markdown case dossier download.

## Run Locally

### Windows PowerShell / CMD
Double-click **`Start_Fraud_Copilot.cmd`** or run:

    .\mvnw.cmd clean verify
    .\mvnw.cmd spring-boot:run

### Executable Production JAR

    java -jar target/fraud-copilot-1.0.0.jar

Open **http://127.0.0.1:8080/** (or `http://localhost:8080/`).

### Docker / Compose

    docker compose up --build

## REST API Overview

| Method & Path | Description |
| --- | --- |
| `POST /api/transactions` | Idempotent payment ingestion (201 new, 200 duplicate, 409 conflict) with Rule + ML evaluation |
| `POST /api/transactions/score` | Stateless dry-run scoring returning ML probability, decision band, and attributions |
| `POST /api/transactions/batch` | Atomic batch ingestion (up to 100 transactions) |
| `POST /api/transactions/simulate/{scenario}` | Simulate `card-testing`, `account-takeover`, `mule-ring`, `structuring`, or `legitimate-invoice` |
| `GET /api/transactions` | Searchable ledger of all payments (flagged & clean) with ML risk scores |
| `GET /api/alerts` | Filterable alert queue (`status`, `rule`, `q`, `band`, `minRisk`) |
| `GET /api/alerts/export.csv` | Download alerts + ML scores as CSV |
| `GET /api/cases/{caseId}` | Full case detail, ML assessment, 30d baseline activity, and graph summary |
| `GET /api/cases/{caseId}/graph` | 30-day Account ↔ Device ↔ Beneficiary link graph |
| `GET /api/cases/{caseId}/report` | Downloadable Markdown + JSON investigation dossier |
| `POST /api/cases/{caseId}/questions` | Ask grounded Investigation Copilot |
| `POST /api/cases/{caseId}/notes` | Save case-scoped analyst note |
| `POST /api/cases/{caseId}/review` | Record analyst disposition (`NEEDS_MORE_INFORMATION`, `ESCALATED`, `CLOSED`) |
| `GET /api/cases/{caseId}/audit` | Chronological hash-chained audit timeline |
| `GET /api/cases/{caseId}/audit/verify` | Verify SHA-256 audit hash chain integrity |
| `GET /api/ml/status` | ML ensemble metrics, ROC/PR curves, feature importances & training history |
| `POST /api/ml/retrain` | Retrain ensemble incorporating analyst review labels |
| `POST /api/ml/config` | Update ML thresholds, auto-flagging & blend weights |
| `GET /api/rules` · `POST /api/rules` | Inspect and dynamically tune rule thresholds |
| `GET /api/analytics/overview` | Platform KPIs, risk distribution, rule breakdown & hourly trend |
| `GET /api/analytics/network` | Global multi-account shared device & beneficiary network graph |
| `GET /api/system/health` · `/actuator/health` | Runtime diagnostics, audit integrity, heap, P50/P95 latency |
