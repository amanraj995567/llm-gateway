# LLM Gateway with Fallback Routing

A single **OpenAI-compatible** endpoint that routes chat requests across multiple LLM providers (OpenAI, Anthropic, Gemini, Groq, Ollama) and **automatically fails over** to the next provider on errors, timeouts, or rate limits.

**Stack:** Java 21 · Spring Boot 4 (Spring MVC + virtual threads) · Redis · PostgreSQL · Resilience4j · Bucket4j · Micrometer / Prometheus / Grafana · Docker

---

## 1. Requirements

**Functional**
- `POST /v1/chat/completions`: OpenAI request/response format, so existing OpenAI SDKs work by just changing the `base_url`.
- Model **aliases** (e.g. `fast`, `smart`, `cheap`) map to an ordered **fallback chain** of `(provider, model)` pairs.
- Fallback on 5xx, timeout, 429, or open circuit. Retries with exponential backoff + jitter for transient errors.
- Routing strategies: `priority`, `lowest-latency`, `lowest-cost`, `weighted`.
- SSE streaming (`stream: true`), normalized to OpenAI chunk format.
- Per-API-key rate limits (requests/min + tokens/min) and monthly budget caps.
- Exact-match response caching (opt-in, deterministic requests only).
- Per-request usage and cost tracking. Prometheus metrics, Grafana dashboards, and active provider health checks.

**Non-functional**
| Target | Value |
|---|---|
| Throughput | ~2,000 RPS sustained |
| Gateway overhead | **< 5 ms p99** (excluding provider time) |
| Availability | **99.9 %**, even with one provider fully down |
| Scaling | Stateless, horizontally scalable instances |
| Security | API keys stored as SHA-256 hashes; provider secrets come from env/secret store |

> **Sizing (Little's Law):** 2,000 RPS × ~4 s avg LLM latency ≈ **8,000 concurrent in-flight requests**. That figure drives the choice of virtual threads.

---

## 2. Architecture

```mermaid
flowchart LR
    C["Client / OpenAI SDK"] --> LB["Load Balancer"]
    LB --> G1["Gateway Instance 1"]
    LB --> G2["Gateway Instance N"]

    subgraph GW["Gateway Instance (stateless)"]
        direction TB
        API["Chat API Controller<br/>(OpenAI-compatible, SSE)"]
        AUTH["Auth Filter<br/>(API key, Caffeine cache)"]
        RL["Rate Limiter<br/>(Bucket4j)"]
        CACHE["Response Cache"]
        ROUTER["Router<br/>(strategy + fallback chain)"]
        EXEC["Resilient Executor<br/>(Retry, CircuitBreaker,<br/>Bulkhead, TimeLimiter)"]
        ADP["Provider Adapters"]
        HC["Health Checker"]
        USAGE["Usage Recorder<br/>(async batch writer)"]
        API --> AUTH --> RL --> CACHE --> ROUTER --> EXEC --> ADP
        EXEC --> USAGE
        HC --> ROUTER
    end

    G1 -.-> GW

    RL <--> R[("Redis<br/>rate limits, cache,<br/>health, spend")]
    CACHE <--> R
    HC <--> R
    AUTH --> PG[("PostgreSQL<br/>keys, routes, pricing,<br/>usage events")]
    USAGE --> PG

    ADP --> OAI["OpenAI"]
    ADP --> ANT["Anthropic"]
    ADP --> GEM["Gemini"]
    ADP --> GRQ["Groq"]
    ADP --> OLL["Ollama (self-hosted)"]

    GW -- "/actuator/prometheus" --> PROM["Prometheus"] --> GRAF["Grafana"]
```

---

## 3. Core Components

| Component | Responsibility |
|---|---|
| **Chat API Controller** | Validates OpenAI-format requests and returns JSON or SSE (`SseEmitter`). Adds `x-request-id` and `x-gateway-provider` headers. |
| **Auth Filter** | Hashes the bearer key and looks it up in a local **Caffeine** cache, then Postgres. Never calls the DB on the hot path. |
| **Rate Limiter** | Bucket4j token buckets in Redis, per key: requests/min, plus tokens/min with a pre-request estimate and post-response correction. Checks the monthly budget too. |
| **Response Cache** | Key = `sha256(normalized request)`. Used only when `temperature == 0` or the `x-cache: on` header is set. TTL-based. |
| **Router** | Turns the model alias into a candidate chain. Drops providers with open circuits or bad health, then orders the rest by strategy (latency EWMA, price per 1M tokens, weight, or priority). |
| **Resilient Executor** | Walks the chain. Per provider it applies **TimeLimiter → Retry (backoff + jitter) → CircuitBreaker → Bulkhead**. A global **deadline budget** caps total time across all attempts. |
| **Provider Adapters** | One per provider. Translate the OpenAI format to and from the native API (Anthropic Messages, Gemini, etc.) and normalize stream chunks, errors, and token usage. |
| **Health Checker** | Scheduled cheap probes (e.g. list models). Combines probe results with live error rate into a health score, shared via Redis. |
| **Usage Recorder** | Puts usage events on a bounded in-memory queue and batch-inserts them into Postgres every ~1 s or 500 events. Keeps the request path free of DB writes. |
| **Metrics** | Micrometer timers and counters: latency per provider, fallback count, circuit state, cache hit ratio, tokens, cost. |

---

## 4. Request Flow

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant G as Gateway
    participant R as Redis
    participant P1 as OpenAI (primary)
    participant P2 as Anthropic (fallback)
    participant DB as Postgres (async)

    C->>G: POST /v1/chat/completions (model=smart)
    G->>G: Auth (Caffeine cache)
    G->>R: Bucket4j consume (rpm/tpm)
    R-->>G: allowed
    G->>R: Cache lookup (if cacheable)
    R-->>G: miss
    G->>G: Router builds chain [OpenAI, Anthropic, Groq]

    alt Happy path
        G->>P1: chat request (timeout 10s)
        P1-->>G: 200 OK + usage
        G-->>C: 200 response (x-gateway-provider: openai)
    else Fallback path
        G->>P1: chat request
        P1-->>G: 503 / timeout
        G->>P1: retry once (backoff + jitter)
        P1-->>G: 503 (circuit breaker records failure)
        Note over G: 429 or open circuit means skip retries, go straight to next provider
        G->>P2: translated request (Anthropic format)
        P2-->>G: 200 OK + usage
        G-->>C: 200 response (x-gateway-provider: anthropic, x-gateway-attempts: 2)
    end

    G-)R: Set cache, increment spend
    G-)DB: Enqueue usage event (batched insert)
```

**Streaming rule:** fallback is only possible **before the first token is sent** to the client. After that, a mid-stream failure ends the stream with an SSE `error` event, since partial output can't be silently replaced.

---

## 5. Data Model

**PostgreSQL** (configuration + durable usage)
```sql
api_keys      (id, key_hash UNIQUE, name, owner, rpm_limit, tpm_limit,
               monthly_budget_usd, allowed_aliases text[], status, created_at)
providers     (id, name, base_url, enabled, timeout_ms, max_concurrency)
models        (id, provider_id, model_name, input_price_per_1m,
               output_price_per_1m, context_window, enabled)
routes        (alias PK, strategy, chain jsonb)   -- [{provider, model, weight}]
usage_events  (id, request_id, api_key_id, alias, provider, model,
               prompt_tokens, completion_tokens, cost_usd, latency_ms,
               status, attempts, cache_hit, created_at)  -- partitioned monthly
usage_daily   (api_key_id, day, provider, requests, tokens, cost_usd)  -- rollup
```

**Redis** (hot, ephemeral state)
| Key | Type | Purpose |
|---|---|---|
| `rl:{keyId}:req` / `rl:{keyId}:tok` | Bucket4j state | Distributed rate limiting |
| `spend:{keyId}:{yyyyMM}` | string (`INCRBYFLOAT`) | Budget enforcement |
| `cache:chat:{sha256}` | string + TTL | Cached responses |
| `health:{provider}` | hash + TTL | Shared health score / last probe |

---

## 6. Key Design Decisions & Trade-offs

| Decision | Why | Trade-off |
|---|---|---|
| **Virtual threads (MVC) over WebFlux** | The workload is I/O-bound with ~8k concurrent waits. Virtual threads give WebFlux-level concurrency with simple blocking code that's easy to debug and stack-trace. | Pinning risk on Java 21 with `synchronized` code (use `ReentrantLock`, up-to-date drivers). Less backpressure tooling than Reactor. |
| **Circuit breaker + retries, not retries alone** | Retries alone pile more load onto a failing provider and burn latency budget. A breaker fails fast (~0 ms) and moves on to the fallback. | More config to tune (failure-rate threshold, wait duration). Breaker state is per instance. |
| **Retry policy by error type** | Retry only transient errors (5xx, connection reset), max 1–2 times. **Never retry 429 or 4xx**, fall back immediately. | Slightly less resilient to one-off blips, but much better tail latency. |
| **Distributed (Redis) rate limiting, local fallback** | Limits stay accurate across N instances. If Redis fails, a local Bucket4j bucket enforces `limit / N`. | ~0.5–1 ms Redis hop per request. Approximate limits during a Redis outage. |
| **Local circuit breakers (per instance)** | No network call on the hot path. At 2k RPS, every instance sees enough traffic to detect failures in seconds. | Instances trip independently. Mitigated by the shared health score in Redis. |
| **Async usage writes** | Keeps Postgres off the hot path, which the < 5 ms overhead target requires. | A crash can lose up to ~1 s of usage events (acceptable for analytics; billing reconciles from provider invoices). |
| **Exact-match cache only** | Deterministic, cheap, no false hits. | Low hit rate for free-form prompts (semantic cache is a future item). |
| **Bulkhead per provider** | A slow provider can't use up all connections or threads. | Requests over the per-provider cap fall back instead of queueing. |

---

## 7. Failure Scenarios

| Scenario | Handling |
|---|---|
| **One provider down / slow** | Timeouts and errors trip its circuit breaker, so later requests skip it instantly and go to the next provider in the chain. Health probes close the circuit after recovery (half-open trial calls). **Users see no errors**, at most slightly higher latency. |
| **Provider rate-limits us (429)** | No retry. Fall back immediately, and lower the provider's routing score for the `Retry-After` window. |
| **Redis down** | Rate limiting switches to a local in-memory Bucket4j (`limit / instances`). Cache is bypassed. Health uses local data only. **The gateway keeps serving traffic** (Redis is a soft dependency). |
| **Postgres down** | Auth and routes are served from the Caffeine cache (unknown keys are rejected: fail closed). Usage events buffer in memory, with a bounded queue that spills to a local file and replays on recovery. |
| **All providers fail** | Stop when the chain or the deadline budget runs out. Return **`503`** in OpenAI error format with `Retry-After` and `x-gateway-attempts` showing each provider's failure reason. Fire an alert. |
| **Gateway instance crash** | The LB health check (`/actuator/health/readiness`) removes it. Clients retry. Graceful shutdown drains in-flight streams. |
| **Mid-stream provider failure** | Send an SSE `error` event and record a partial-usage event. No silent switch (see §4). |

---

## 8. Scalability & Deployment

- **Stateless instances**: all shared state lives in Redis and Postgres, so any instance can serve any request.
- **Horizontal scaling**: run N+1 instances behind a load balancer. Autoscale (Kubernetes HPA) on **in-flight requests** and CPU, not just CPU, since most time is spent waiting on I/O.
- **Connection pooling**: a dedicated HTTP client pool per provider with keep-alive and HTTP/2 where supported.
- **Redis**: a managed instance with a replica (Sentinel/Cluster) is enough. The load is ~2–3 small ops per request.
- **Postgres**: off the hot path. Monthly partitions on `usage_events`, plus a read replica for dashboards.
- **Local dev**: `docker-compose` with 2 gateway instances, Redis, Postgres, Prometheus, Grafana, and Ollama (so fallback can be tested with no paid keys).
- **Load testing**: k6/Gatling against a **mock provider** (configurable latency and error rate) to prove the < 5 ms p99 overhead and the fallback behaviour.

---

## 9. Future Improvements

- **Semantic cache** (embeddings + pgvector) for similar, not just identical, prompts.
- **Hedged requests**: if the primary hasn't answered by its p95 latency, also send to the secondary and use whichever answers first.
- **Adaptive routing** based on real-time success rate × latency × cost (multi-armed bandit).
- Tool/function-calling and vision normalization across providers.
- Guardrails: PII redaction, prompt-injection filters, content moderation.
- Kafka for usage events, and a ClickHouse analytics store.
- Admin UI for keys, routes, and budgets. Bring-your-own-provider-key per tenant.
- Multi-region active-active deployment with geo-routing.
