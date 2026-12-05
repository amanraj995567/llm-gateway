
# LLM Gateway – Multi-Provider Routing & Automatic Failover

A centralized, OpenAI-compatible gateway that routes LLM requests across multiple providers, including OpenAI, Anthropic, Gemini, Groq, and Ollama.

The gateway provides a unified API for interacting with different LLM providers, with intelligent model routing, automatic failover, rate limiting, response caching, and usage tracking.

## Tech Stack

**Backend:** Java 21, Spring Boot 4, Spring MVC, Virtual Threads

**Database & Cache:** PostgreSQL, Redis, Caffeine

**Resilience:** Resilience4j, Bucket4j

**Monitoring:** Micrometer, Prometheus, Grafana

**Infrastructure:** Docker

---

## 1. High-Level Architecture

The gateway acts as an intermediary between clients and multiple LLM providers. Clients communicate through a single API while the gateway handles authentication, routing, provider communication, and failure recovery.

```mermaid
flowchart TB
    C["Client / OpenAI SDK"] --> LB["Load Balancer"]
    LB --> GW["LLM Gateway"]

    subgraph CORE["Gateway Processing"]
        direction TB
        GW --> AUTH["Authentication"]
        AUTH --> RL["Rate Limiter"]
        RL --> CACHE["Response Cache"]
        CACHE --> ROUTER["Model Router"]
        ROUTER --> EXEC["Resilient Executor"]
        EXEC --> ADAPTER["Provider Adapters"]
    end

    ADAPTER --> OAI["OpenAI"]
    ADAPTER --> ANT["Anthropic"]
    ADAPTER --> GEM["Gemini"]
    ADAPTER --> GROQ["Groq"]
    ADAPTER --> OLL["Ollama"]

    RL <--> REDIS[("Redis")]
    CACHE <--> REDIS
    ROUTER <--> REDIS

    AUTH <--> PG[("PostgreSQL")]
    EXEC --> USAGE["Usage Recorder"]
    USAGE --> PG

    GW --> PROM["Prometheus"]
    PROM --> GRAF["Grafana"]

    classDef client fill:#dbeafe,stroke:#2563eb,color:#1e3a8a,stroke-width:2px
    classDef core fill:#dcfce7,stroke:#16a34a,color:#14532d,stroke-width:1.5px
    classDef routing fill:#ede9fe,stroke:#7c3aed,color:#4c1d95,stroke-width:2px
    classDef provider fill:#ffedd5,stroke:#ea580c,color:#7c2d12,stroke-width:2px
    classDef storage fill:#f3f4f6,stroke:#6b7280,color:#111827,stroke-width:2px
    classDef monitoring fill:#fce7f3,stroke:#db2777,color:#831843,stroke-width:1.5px

    class C,LB,GW client
    class AUTH,RL,CACHE,EXEC,ADAPTER,USAGE core
    class ROUTER routing
    class OAI,ANT,GEM,GROQ,OLL provider
    class REDIS,PG storage
    class PROM,GRAF monitoring
```

### Architecture Overview

| Component | Responsibility |
|---|---|
| API Gateway | Exposes a unified OpenAI-compatible API. |
| Authentication | Validates client API keys. |
| Rate Limiter | Enforces request, token, and spending limits. |
| Response Cache | Stores eligible responses to avoid repeated provider calls. |
| Model Router | Selects providers based on routing policies. |
| Resilient Executor | Handles retries, timeouts, circuit breakers, and failover. |
| Provider Adapters | Converts requests and responses between provider-specific formats. |
| Usage Recorder | Tracks token consumption, latency, and estimated costs. |

---

## 2. Request Lifecycle

A typical request passes through the following stages:

1. **Authentication:** Validates the API key using a local cache with PostgreSQL as the backing store.
2. **Rate Limiting:** Checks request limits, token limits, and monthly spending budgets using Redis.
3. **Response Caching:** Checks whether an eligible response already exists in Redis.
4. **Model Routing:** Resolves the requested model alias into an ordered provider fallback chain.
5. **Provider Execution:** Converts the request into the selected provider's native format.
6. **Failure Recovery:** Retries eligible transient failures and switches to the next available provider when necessary.
7. **Usage Tracking:** Records provider, model, token usage, latency, and estimated cost asynchronously.

## 3. Provider Routing & Automatic Failover

Clients can request a logical model alias instead of directly specifying a provider-specific model.

Example:

```text
model = "smart"

Fallback Chain:
    1. OpenAI
    2. Anthropic
    3. Groq
```

The router supports different selection strategies:

- **Priority:** Uses providers in configured order.
- **Lowest Latency:** Prefers providers with lower observed latency.
- **Lowest Cost:** Prefers providers with lower token pricing.
- **Weighted:** Selects providers based on configured weights.

### Failover Flow

```mermaid
flowchart TD
    A["Incoming LLM Request"] --> B["Select Primary Provider"]
    B --> C["Execute Request"]
    C --> D{"Successful Response?"}

    D -->|Yes| E["Return Response to Client"]
    D -->|No| F{"Retryable Error?"}

    F -->|Yes| G["Retry with Backoff"]
    G --> H{"Retry Successful?"}
    H -->|Yes| E
    H -->|No| I["Check Next Provider"]

    F -->|No| I
    I --> J{"Fallback Available?"}

    J -->|Yes| K["Execute Next Provider"]
    K --> D
    J -->|No| L["Return 503 Error"]
    
    classDef success fill:#dcfce7,stroke:#16a34a,color:#14532d
    classDef failure fill:#fee2e2,stroke:#dc2626,color:#7f1d1d
    classDef process fill:#dbeafe,stroke:#2563eb,color:#1e3a8a
    classDef decision fill:#fef3c7,stroke:#d97706,color:#78350f

    class E success
    class L failure
    class A,B,C,G,I,K process
    class D,F,H,J decision
```

**Streaming behaviour:** Failover is possible only before the first token is sent to the client. A failure after streaming begins results in an SSE error event rather than silently switching providers.

---

## 4. Resilience & Failure Handling

The gateway uses Resilience4j to improve reliability when external providers become unavailable or unstable.

| Mechanism | Purpose |
|---|---|
| Retry | Retries eligible transient failures using exponential backoff and jitter. |
| Circuit Breaker | Temporarily blocks calls to unhealthy providers. |
| Time Limiter | Prevents requests from waiting indefinitely. |
| Bulkhead | Isolates provider resources to prevent resource exhaustion. |
| Fallback Routing | Moves to another provider when the current provider fails. |

### Failure Scenarios

| Scenario | Handling |
|---|---|
| Provider timeout / 5xx | Retry transient failures, then attempt the next provider. |
| Provider rate limit (429) | Skip retries and fall back immediately. |
| Provider unavailable | Circuit breaker prevents repeated calls. |
| Redis unavailable | Use local rate-limit fallback and bypass caching. |
| PostgreSQL unavailable | Serve cached configuration and buffer usage events. |
| All providers fail | Return an OpenAI-compatible 503 error. |

---

## 5. Data Storage

The system uses PostgreSQL for persistent data and Redis for frequently accessed, distributed state.

### PostgreSQL

Stores durable application data:

- API keys and client configuration.
- Provider and model information.
- Model pricing and routing configuration.
- Request usage history.
- Daily usage summaries.

### Redis

Stores frequently accessed and temporary data:

- Distributed rate-limit counters.
- Monthly spending counters.
- Cached LLM responses.
- Provider health information.

### Caffeine

Maintains a local API-key cache to reduce repeated database lookups during authentication.

---

## 6. Key Design Decisions

| Decision | Reason |
|---|---|
| Java Virtual Threads | Handle high concurrency for I/O-bound LLM requests with straightforward blocking code. |
| Spring MVC over WebFlux | Keeps request processing simpler while supporting concurrent provider calls. |
| Redis-based Rate Limiting | Maintains shared limits across multiple gateway instances. |
| Circuit Breaker + Retry | Prevents repeated calls to failing providers while allowing recovery. |
| Asynchronous Usage Tracking | Keeps database writes outside the critical request path. |
| Provider Adapter Pattern | Allows new providers to be integrated without changing the client-facing API. |
| Stateless Gateway | Supports horizontal scaling behind a load balancer. |

---

## 7. API Usage

The gateway exposes an OpenAI-compatible endpoint.

**Endpoint:**

```http
POST /v1/chat/completions
```

**Example Request:**

```json
{
  "model": "smart",
  "messages": [
    {
      "role": "user",
      "content": "Explain microservices architecture."
    }
  ],
  "stream": false
}
```

Existing OpenAI SDK clients can integrate with the gateway by changing their `base_url` to the gateway endpoint.

---

## 8. Monitoring & Observability

The system uses Micrometer, Prometheus, and Grafana to monitor application and provider performance.

Key metrics include:

- Request count and response latency.
- Provider-specific success and failure rates.
- Fallback attempts.
- Circuit breaker states.
- Cache hit ratio.
- Token consumption and estimated cost.

---

## 9. Future Enhancements

- Semantic caching using embeddings and pgvector.
- Kafka-based asynchronous usage event processing.
- Adaptive routing using real-time provider performance.
- Tool calling and vision support across providers.
- Admin dashboard for API keys, routing policies, and spending limits.
- Multi-region deployment.

---

**Project Goal:** Build a reliable abstraction layer over multiple LLM providers, allowing applications to interact with different models through a single consistent API while improving availability, observability, and cost control.
