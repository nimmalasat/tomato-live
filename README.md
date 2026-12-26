# Tomato Live

Order dispatch and live tracking backend.

When food is ready, the nearest free rider is offered the order, and the customer follows the
rider live with an ETA.

**Stack:** Java 21, Spring Boot 4.1, PostgreSQL 16, Redis 7, Flyway, SSE, Gemini.
API docs: `/docs` (Swagger UI), spec at `/v3/api-docs`.
Demo UI: `/`. It creates real records, and marking an order READY queues a real dispatch job on
the current deployment, so try the full flow on an isolated staging environment.

## Feature status

| Requirement | Status |
|---|---|
| M1 Auth, roles, validation, one error format | Implemented |
| M2 Order state machine, idempotent creation | Implemented |
| M3 Rider locations, offline after 60 s | Implemented (Redis GEO) |
| M4 Dispatch, 30 s offers, capacity | Implemented; slow under full load on free hosting (below) |
| M5 Live tracking and ETA | Implemented (SSE) |
| M6 Signed, idempotent payment webhook | Implemented; signed, forged and replayed events checked on the deployed app |
| M7 AI support and delay reasons | Implemented; a grounded AI answer checked on the deployed app |
| G1 Dispatch race tests, G2 simulator | Implemented |
| Bonus: batching, surge, rate limiting | Not implemented |

## Trying the deployed app

The free server sleeps when idle. The first request can take about 1.5 minutes; wait until
`/actuator/health` reports `UP`. `/` opens the demo page.

Register a throwaway account on the demo page (never reuse a password).
When `EVAL_ENDPOINTS_ENABLED=true`, "Create demo actors" and `POST /api/eval/actors` create
users and tokens.

## Reviewer guide (about 5 minutes)

Open https://tomato-live-1-pk1q.onrender.com (the first load can take about 1.5 minutes) and do
these in order, in one browser tab. Reloading the page clears the demo actors.

1. **Login & roles:** click "Create demo actors".
2. **Place order:** click "Place order". "Retry same idempotency key" returns the same order.
3. **Payment:** paste `whsec_aiopen_r2_test` into Webhook secret, then click "Sign and send payment
   event". To check replay protection, paste it again and replay the event (expect 409).
4. **Restaurant:** click "Accept paid order". Do not mark it READY yet.
5. **Rider location:** click "Start 5-second pings" and wait for a successful response.
6. **Restaurant:** click "Mark READY" and confirm. Do this within 60 seconds of leaving Rider
   location, or the rider counts as offline.
7. **Dispatch:** click "Check offers" and accept within 30 seconds. If there is no offer, send
   another ping and check again.
8. **Live tracking:** click "Connect to live stream" to see the current status and ETA.
9. **AI support:** click "Ask support". `"source":"template"` means the fallback answer was used.
10. **Dispatch:** click "Mark PICKED_UP", then "Mark DELIVERED".

Leaving the Rider location tab stops the pings, so this single page does not show the rider moving.
Use `simulator/Simulator.java` or the API to see live location events.

## Deployment and verification

- App: https://tomato-live-1-pk1q.onrender.com
- Swagger: https://tomato-live-1-pk1q.onrender.com/docs
- E2E on an isolated staging environment (25 Dec 2026): 35 PASS, 0 FAIL, 0 BLOCKED.
- Dispatch was not tested on production.
- The duplicate check repeats an accept by one rider; the capacity check is sequential, not concurrent.

Always pass `-BaseUrl` when running the E2E script:

```powershell
.\scripts\tomato-live-e2e-test.ps1 -BaseUrl "https://<staging-host>"
```

Dispatch testing also requires both opt-in switches and a separately isolated staging
database and Redis:

```powershell
.\scripts\tomato-live-e2e-test.ps1 -BaseUrl "https://<isolated-staging-host>" `
    -AllowDispatch -ConfirmIsolatedDispatchEnvironment
```

### Load test on free hosting

Staging on a free Render instance (25 Dec 2026), 300 orders, 100 riders, one run:
all 300 delivered, 0 errors, 0 double assignments, 0 capacity violations, 382 s in total.
READY to assigned: p50 106 s, p95 168 s, max 173 s. This does not meet "within seconds".
The CPU limit was reached during part of the run. The deployed main app was not load tested.

The deployment sets these variables: `SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT=30000`,
`SERVER_TOMCAT_THREADS_MAX=40`, `JAVA_TOOL_OPTIONS=-XX:TieredStopAtLevel=1 -Xss512k`.

## Architecture

Details and trade-offs: [ARCHITECTURE.md](ARCHITECTURE.md).

A modular monolith. Dispatch never runs inside the HTTP request.

```mermaid
flowchart LR
    C[Customer] & R[Restaurant] & D[Rider] --> API[REST API]
    P[Payment provider] -->|signed webhook| API
    API --> PG[(PostgreSQL)]
    API -->|pings| RD[(Redis GEO)]
    PG -->|jobs| W[Dispatch worker]
    W -->|nearest riders| RD
    W -->|offer| PG
    API -->|SSE| C
    API -->|function calling| AI[Gemini]
```

## Measured results

Run on one Windows laptop with the bundled simulator (100 riders, orders spread over 120 s).
Times are from READY to assigned.

| Orders | p50 | p95 | max | Errors | Double assignments | Capacity violations |
|---|---|---|---|---|---|---|
| 200 | 720 ms | 1359 ms | 1539 ms | 0 | 0 | 0 |
| 300 | 826 ms | 1301 ms | 1452 ms | 0 | 0 | 0 |

Wait 70 seconds between runs. Riders from the previous run stay online for up to 60 seconds,
and offers sent to them expire after 30 seconds.

## Needs

JDK 21, Maven 3.9, PostgreSQL 16, Docker with Compose.

## Setup (Windows PowerShell, from the project folder)

```powershell
# 1. Use JDK 21 in this window
$env:JAVA_HOME = (Get-ChildItem "C:\Program Files\Eclipse Adoptium\jdk-21*" | Select-Object -First 1).FullName
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

# 2. Create the database user and databases (asks for the postgres password).
#    Choose a password made of letters and digits.
$pw = Read-Host "New password for tomato_app"
& "C:\Program Files\PostgreSQL\16\bin\psql.exe" -U postgres -h localhost -v "app_password=$pw" -f scripts\setup-db.sql

# 3. Create .env with the same password
(Get-Content .env.example) -replace '^DB_PASSWORD=.*', "DB_PASSWORD=$pw" | Set-Content -Encoding ascii .env

# 4. Start Redis
docker compose up -d --wait redis

# 5. Test, then run
mvn -B verify
mvn spring-boot:run
```

In a second window:

```powershell
curl.exe -i http://localhost:8080/actuator/health
```

Expect status 200, with `db` and `redis` both `UP`.

## Run the app in Docker (optional)

```powershell
docker compose --profile app up -d --build
```

The container reaches PostgreSQL on Windows through `host.docker.internal`.
If it cannot connect, check `docker compose logs app` and PostgreSQL's
`listen_addresses` and `pg_hba.conf`.

## Configuration

Set in `.env` or as environment variables; see `.env.example`.
`DB_PASSWORD` is required. Never commit `.env`.

## Tests

`mvn verify` uses the `tomato_test` database and Redis database 1.

## Contract fixed by the problem statement

- Endpoints: `POST /api/orders` (`Idempotency-Key`), `POST /api/orders/:id/status`,
  `POST /api/riders/:id/location`, `POST /api/riders/:id/offers/:offerId/accept`,
  `GET /api/orders/:id`, `GET /api/orders/:id/track`, OpenAPI at `/docs`.
- Test hooks: `POST /api/eval/actors` (env flag), `GET /api/riders/:id/offers`.
- Webhook: `POST /api/payments/webhook`, body
  `{"id","type":"payment.succeeded","data":{"order_id","amount"}}`, header
  `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`.
- Order JSON includes `id`, `status`, `total`.
- `POST /api/support/ask` for AI support.

## Authentication

Add to `.env`: `JWT_SECRET` (32+ random characters, required), `EVAL_ENDPOINTS_ENABLED`,
and optionally `ADMIN_EMAIL` and `ADMIN_PASSWORD`.

| Endpoint | Access |
|---|---|
| `POST /api/auth/register` | Public. Roles CUSTOMER, RESTAURANT, RIDER |
| `POST /api/auth/login` | Public |
| `GET /api/auth/me` | Any valid token |
| `GET /api/admin/ping` | ADMIN |
| `POST /api/eval/actors` | Public, exists only when `EVAL_ENDPOINTS_ENABLED=true` |

Send tokens as `Authorization: Bearer <token>`. A restaurant registration needs `lat` and `lng`.

## Orders

`POST /api/orders` (CUSTOMER, header `Idempotency-Key`):

```json
{"restaurant_id":"<uuid>","items":[{"name":"Dosa","quantity":2,"price":125.00}],
 "drop":{"lat":12.97,"lng":77.59}}
```

`POST /api/orders/:id/status` takes `{"status":"ACCEPTED"}`.

| Change | Who |
|---|---|
| PLACED to ACCEPTED (paid only), ACCEPTED to READY | The order's restaurant |
| READY to PICKED_UP to DELIVERED | The assigned rider |
| Cancel | Customer while PLACED; restaurant or admin until READY |

## Payments

Set `WEBHOOK_SECRET` (required). `POST /api/payments/webhook`:

| Case | Response |
|---|---|
| Accepted | 200 `{"status":"PAID"}` (or `ALREADY_PAID`, `REFUND_NEEDED`, `IGNORED`) |
| Missing, forged, or older than 5 minutes | 401 |
| Event ID already processed | 409, no change |
| Amount differs from total | 422 |
| Unknown order | 404 |

`REFUND_NEEDED` is recorded in `payment_events`; no refund is issued automatically.

## Rider locations

`POST /api/riders/:id/location` with `{"lat":12.97,"lng":77.59}`, by that rider only, every
5 seconds. Positions are kept in Redis GEO. A rider silent for 60 seconds is offline:
searches ignore them at once and a sweeper removes them within about 5 seconds.

## Dispatch

Marking an order `READY` saves a job in PostgreSQL in the same transaction. A worker offers it
to the nearest online rider with a free slot, within 10 km. The offer lasts 30 seconds.

| Endpoint | Result |
|---|---|
| `GET /api/riders/:id/offers` | `{"offers":[{"offer_id","order_id"}]}` |
| `POST /api/riders/:id/offers/:offerId/accept` | 200, or 409 if expired or withdrawn |
| `POST /api/riders/:id/offers/:offerId/reject` | 200; the next rider is asked |

Double assignment is prevented by an order row lock, conditional updates and unique indexes.
A pending offer holds one capacity slot. Known limit: a rider who goes offline after
accepting is not reassigned automatically.

## Live tracking

`GET /api/orders/:id/track` with the Bearer token returns Server-Sent Events:

| Event | Data |
|---|---|
| `snapshot` | `order_id, status, rider_id, lat, lng, eta_seconds` (first event) |
| `rider_assigned` | `order_id, rider_id` |
| `location` | `order_id, lat, lng` |
| `eta` | `order_id, eta_seconds` |
| `status` | `order_id, status` (the stream closes on DELIVERED or CANCELLED) |

```powershell
curl.exe -N -H "Authorization: Bearer $token" http://localhost:8080/api/orders/$id/track
```

Updates are checked every second. ETA uses straight-line distance x 1.3 at 20 km/h, without
traffic. A browser `EventSource` cannot set the header; use a fetch-based SSE client.

## AI support

`POST /api/support/ask` (customer) with `{"order_id":"<uuid>","question":"Where is my order?"}`.
`order_id` is optional. Set `GEMINI_API_KEY` in `.env`; `GEMINI_MODEL` defaults to
`gemini-3.5-flash-lite`. The model reads data only through `getOrderDetails`,
`getRiderLocation`, `getDeliveryETA` and `getOrderStatusHistory`, bound to an order the caller
owns. The response also carries status, ETA and delay reasons read directly from the database.
Without a key, or if the call fails, a template answer is returned (`"source":"template"`).

Admins can read delay counts at `GET /api/admin/delays`. On a free AI tier use test data only.

## Simulator and load test

Start the app with `EVAL_ENDPOINTS_ENABLED=true`, then in a second window:

```powershell
java simulator\Simulator.java                 # 200 orders, 100 riders, over 2 minutes
java simulator\Simulator.java 300 100 120     # load test
```

It pays and prepares each order, moves riders, accepts every offer twice at once and reports
double assignments, capacity violations and time from READY to assignment. Trips are
compressed to about 10 seconds. Set `BASE_URL` or `WEBHOOK_SECRET` if they differ.

## Known limits

- A rider who goes offline after accepting is not reassigned automatically.
- There is no menu, so item prices come from the client.
- ETA uses straight-line distance and fixed speeds, without traffic data.
- SSE checks each subscriber every second; many more viewers would need a publish/subscribe relay.
- `POST /api/riders/:id/location` returned occasional 500s in early load runs. The cause was not
  found, and it did not recur in the runs above.
- A repeated payment event is not processed again and returns 409.

## AI usage log

| Tool | Used for |
|---|---|
| Claude | Checking the deployment, auditing the code against the brief, diagnosing load test failures, drafting this README and ARCHITECTURE.md, polishing the demo page UI |
| GitHub Copilot | Co-authoring the demo page commits |

The product itself calls Gemini for `/api/support/ask`.
