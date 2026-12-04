# AI Knowledge & Decision Assistant

A multi-tenant knowledge assistant built with Java 21, Spring Boot 3, H2/PostgreSQL, PDFBox, Lucene, LangChain4j embeddings, Anthropic, and a plain HTML/JavaScript frontend.

## Prerequisites

- Java 21
- Maven 3.9+
- Docker Desktop (optional)
- Anthropic API key (optional)

## Local Setup

If Java 21 and Maven are not yet on `PATH`, set Java explicitly:

```powershell
$env:JAVA_HOME="C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot"
$env:Path="$env:JAVA_HOME\bin;$env:Path"
& C:\tools\apache-maven-3.9.9\bin\mvn.cmd spring-boot:run
```

The `C:\tools\apache-maven-3.9.9` path is machine-specific. If Java 21 and Maven are on `PATH`, run simply:

```powershell
mvn spring-boot:run
```

Open `http://localhost:8080`. Set `ANTHROPIC_API_KEY` to enable Claude; without it the app uses extractive mode.

## Environment

Spring reads environment variables directly; no dotenv library or separate environment-file loader is required. Set variables in PowerShell before starting the app:

```powershell
$env:DATABASE_URL="jdbc:postgresql://localhost:5432/assistant"
$env:DATABASE_USERNAME="assistant"
$env:DATABASE_PASSWORD="change-me"
$env:JWT_SECRET="a-long-random-secret"
$env:ANTHROPIC_API_KEY=""
```

`.env.example` documents the available settings. Docker Compose can also read matching shell variables. For local H2 development, only `JWT_SECRET` and optionally `ANTHROPIC_API_KEY` need to be set.

## Docker

```powershell
docker compose up --build
```

Open `http://localhost:8080` after the application starts.

## Architecture

```mermaid
flowchart LR
  V[Visitor] -->|token + question| API["/api/ask"]
  API --> ORG[Resolve org from assistant token]
  ORG --> RET[Per-org RRF retrieval]
  RET --> CLS[Question classifier]
  CLS --> DEC{Decision path?}
  DEC -->|Yes| LLM1[LLM decomposes facts/conditions]
  LLM1 --> SYS[Parallel Boolean/Score/Choice decisions]
  SYS --> APP[Application combines verdict]
  APP --> LLM2[LLM final grounded answer]
  DEC -->|No| LLM3[LLM grounded answer]
  LLM2 --> CIT[Citation verifier]
  LLM3 --> CIT
  CIT --> USAGE[Usage event]
```

## Knowledge Processing

PDFBox extracts text page by page. Text is chunked to approximately 500 words with 80-word overlap, never crossing page boundaries. Apache Lucene provides the BM25 side of retrieval and each organization has a separate Lucene/vector index. Reciprocal Rank Fusion combines vector and keyword ranks. References retain filename and page metadata.

The default retrieval mode is `bm25-deterministic-vector`: Apache Lucene BM25 performs the primary keyword ranking, while the deterministic local vector side provides a fast, reproducible tie-breaker for demos and tests. It is not intended to replace a production semantic model. Replacing this tie-breaker with LangChain4j all-MiniLM-L6-v2 is the documented production improvement.

## AI Responsibilities

| Component | Responsibility |
|---|---|
| LLM | Decompose eligible factual conditions and generate natural language |
| BooleanDecision | Evaluate numeric and equality policy conditions |
| ScoreDecision | Normalize retrieved policy support |
| ChoiceDecision | Select the applicable policy category |
| Application logic | Run decisions in parallel, combine evidence, choose ELIGIBLE/NOT_ELIGIBLE/NEEDS_REVIEW |
| Citation verifier | Strip citations not backed by retrieved chunks |

BooleanDecision, ScoreDecision and ChoiceDecision are our **System 1 models**: deterministic, fast, rule-based components that do not call an LLM. They differ from the LLM in purpose and timing: the LLM understands/decomposes text and writes natural language, while System 1 decisions evaluate facts and policy support as typed, auditable values. The application executes the decision components with `CompletableFuture`, so independent conditions run in parallel on the JVM thread pool and application code combines their outputs.

## Why this split

- The LLM extracts user facts and identifies policy conditions without being responsible for the final eligibility verdict.
- Application code and System 1 decisions evaluate those facts against rules, making outcomes repeatable and auditable.
- The LLM receives only the structured verdict, evidence, and retrieved context, so it can explain the result without inventing the decision.
- This separation reduces LLM calls and keeps low-risk structured work fast and deterministic.

## Security and Isolation

- Admin JWT claims contain `org_id`; request bodies and queries never supply tenant identity.
- Assistant tokens are cryptographically random opaque IDs resolved to `org_id` server-side.
- Admin JWTs are rejected at `/api/ask`; assistant tokens cannot access `/api/**` admin routes.
- Document queries require `org_id` plus document ID.
- PDF files are stored under `uploads/{orgId}/{docId}.pdf` and have no public static route.
- Regeneration replaces the token immediately.

## API

- `POST /api/auth/register`
- `POST /api/auth/login`
- `GET /api/org/me`
- `GET /api/documents`
- `POST /api/documents`
- `DELETE /api/documents/{documentId}`
- `GET /api/assistant`
- `POST /api/assistant/regenerate`
- `GET /api/assistant/embed-code`
- `GET /api/usage`
- `POST /api/ask`
- `GET /a/{token}`
- `GET /external_page.html`

## Embed code

The dashboard returns this iframe pattern:

```html
<iframe
  src="http://localhost:8080/a/ASSISTANT_TOKEN"
  width="380"
  height="620"
  title="AI Assistant">
</iframe>
```

Replace `ASSISTANT_TOKEN` with the token obtained from `/api/assistant`. For the script form, `/embed.js` reads the `data-token` attribute and creates the iframe. Open `src/main/resources/static/external_page.html` in a browser only while Spring is running on port 8080, replace `REPLACE_WITH_ASSISTANT_TOKEN`, and then open `http://localhost:8080/external_page.html`.

## Mandatory Limits

- 10 PDFs per organization
- 20 pages per PDF
- 10 MB per PDF
- PDF-only, no encrypted PDFs, and no scanned/empty-text PDFs

## Error handling

| Case | HTTP status | User-facing message |
|---|---:|---|
| Empty question | 400 | Question cannot be empty |
| Question over 2000 characters | 400 | Question is limited to 2000 characters |
| Invalid/inactive assistant token | 401 | Invalid or inactive assistant token |
| Admin JWT on `/api/ask` | 401 | Admin JWT is not accepted on the public ask endpoint |
| Non-PDF upload | 400 | Only PDF files are accepted |
| PDF over 10 MB | 413 | PDF exceeds the 10 MB size limit |
| More than 10 PDFs | 400 | Maximum of 10 PDFs reached |
| PDF over 20 pages | 400 | PDF exceeds the 20 page limit |
| Password-protected PDF | 400 | Password-protected PDFs are not supported |
| Corrupt PDF | 422 | Invalid or corrupt PDF |
| Scanned/empty-text PDF | 422 | Scanned or empty-text PDFs are not supported |
| Document from another org | 404 | Document not found |
| No relevant knowledge | 200 | The knowledge base does not contain information to answer this. |
| LLM/API failure | 200 | Extractive mode answer with a notice that the app is running without an LLM |

## Sample data and test questions

`sample_data/northfield/` contains Northfield University's three PDFs: `Scholarship_Rules.pdf`, `Admissions_Guidelines.pdf`, and `Student_Handbook.pdf`. `sample_data/careplus/` contains CarePlus Health's `Leave_Policy.pdf`, `Claims_Procedure.pdf`, and `Benefits_Overview.pdf`. `sample_data/test_questions.json` contains at least 10 questions per organization.

The multi-condition example is “I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?” and exercises multiple structured decisions. The comparison examples also demonstrate the decision-capable path. The campus-mascot, Northfield-mascot, and similar questions are not in the knowledge base and should produce unable-to-answer responses.

## Additional Demo Resources

This repository also includes supplementary resources to help developers, testers, and reviewers understand and evaluate KnowlyAI.

### 1. API Testing Guide

**File:** `docs/KnowlyAI_API_Testing_Guide.pdf`

The API Testing Guide provides practical instructions for testing the application's endpoints and validating its functionality.

It covers:

- Organization registration and login
- JWT authentication
- Organization profile and details
- PDF document upload and deletion
- Assistant token generation and regeneration
- Public question-answering API
- Usage tracking API
- Multi-tenant security and organization isolation
- API testing commands
- End-to-end testing checklist

### 2. Sample Knowledge Base PDF

**File:** `sample_data/demo/Northfield_University_Sample_Knowledge_Base.pdf`

This is a fictional university policy document provided for demonstration and testing purposes.

It contains:

- Merit scholarship eligibility criteria
- Sports scholarship eligibility criteria
- GPA and academic-year requirements
- Scholarship application procedures
- Student support information
- Frequently asked questions

### 3. How to Run the Demo

Follow these steps to test the sample knowledge base:

1. Clone this repository.
2. Start the application using the setup instructions above.
3. Open `http://localhost:8080` in your browser.
4. Register a new organization or sign in.
5. Navigate to the **Knowledge Base** section.
6. Upload `Northfield_University_Sample_Knowledge_Base.pdf`.
7. Wait for the document processing and indexing to complete.
8. Navigate to the **Assistant** section.
9. Generate or retrieve your assistant URL.
10. Open the public assistant page.
11. Ask questions based on the uploaded university policy document.

### 4. What Reviewers Can Test

The sample knowledge base can be used to evaluate:

- PDF upload and text extraction
- Knowledge-base indexing and retrieval
- Direct factual questions
- Policy-related questions
- Procedural questions
- Boolean decision components
- Score-based decision components
- Choice-based decision components
- `ELIGIBLE`, `NOT_ELIGIBLE`, and `NEEDS_REVIEW` outcomes
- Document citations and page references
- Out-of-scope question handling

### 5. Important Notes

- The sample university, policies, scholarship rules, and eligibility criteria are fictional.
- These resources are intended exclusively for software testing and demonstration.
- They must not be treated as real university regulations.
- Each organization's uploaded documents must remain isolated from other organizations.
- The API Testing Guide is included to help developers and reviewers reproduce the application's functionality.

## Tests

`mvn test` runs the JUnit 5 and MockMvc suites. The Phase 1 suite covers registration/login, organization/assistant retrieval, admin-token/assistant-token separation, and regeneration. `IsolationTests` verifies that retrieval metadata always belongs to the requested `orgId` and that an org cannot receive chunks for another org.

Run the cross-tenant check directly with:

```powershell
mvn test -Dtest=IsolationTests
```

The same suite also demonstrates the required `orgId` guard: `retrieve(null, question, topK)` is rejected instead of silently falling back to a default tenant.

## Known Limitations

- H2 is the development database; PostgreSQL is supported via environment variables.
- OCR is not implemented.
- The sample implementation uses an in-process vector map and should use a durable vector database in production.
- BM25 persistence, async ingestion, rate limiting, refresh tokens, and observability should be added for production.
