# System Design Labs

Hands-on system design exercises built with Java 21 and Spring Boot. The labs use API requests, application logs, SQL queries, and design diagrams to explore backend patterns.

## Labs

| Lab | What it demonstrates |
| --- | --- |
| Redis cache-aside | Cache product reads for 25–35 seconds with `@Cacheable`. Compare a cache miss, a cache hit, and a read after expiration. |
| Redis cache invalidation | Update a product in PostgreSQL and remove its cached copy with `@CacheEvict`. The next read fetches and caches the updated product. (Lab 2) |
| Redis cache refresh | Update PostgreSQL and replace the cached product with `@CachePut`. The next read gets the updated value from Redis. (Lab 3, current implementation) |
| Redis cache stampede prevention | Use `@Cacheable(sync = true)` with a locking Redis writer. In a test with 10 concurrent requests for the same uncached product, PostgreSQL queries dropped from 10 to 1. |
| Redis negative caching | Cache missing products for 25–35 seconds. Repeat requests return `404` without another PostgreSQL query. |
| Redis TTL jitter | Vary the 30-second base TTL by up to five seconds in either direction. This spreads out expirations and helps reduce database load spikes. |
| Redis rate limiting | Allow five product GET requests per client in a 60-second window. Redis runs a Lua script to update the counter and expiration atomically. |
| Lab 1 — PostgreSQL monthly partitioning | Route kiosk transactions into monthly partitions by sale date. |
| Lab 2 — Read replicas | Design exercise on offloading ADM reports and understanding replica lag. |
| Lab 3 — Location-based sharding | Design exercise on routing kiosk writes and combining report totals. |
| Lab 4 — Composite indexing | Search sales by location and date on the shared partitioning demo table. |
| Kafka Lab 1 — Kiosk sales with an outbox | Publish sale events to independent consumer groups and verify recovery after a Kafka outage. |
| Kafka Lab 2 — Idempotent inventory consumer | Replay a sale event and verify that stock is deducted once. |

| URL Shortener Lab 1 | Generate Base62 codes with a Redis counter and cache PostgreSQL mappings for HTTP redirects. |

### Existing PostgreSQL volume

If this project already initialized PostgreSQL with the `products` database, stop the Spring Boot app and close sessions connected to that database. Start PostgreSQL with `docker compose up -d postgres`, then rename the database in place to keep its tables and data.

```powershell
docker compose exec postgres psql -X -v ON_ERROR_STOP=1 -U lab -d postgres -c "ALTER DATABASE products RENAME TO retail_kiosk_lab;"
```

A fresh volume initializes `retail_kiosk_lab` automatically.

Application and lab tables use the `kskdb` schema. For interactive SQL, run `SET search_path TO kskdb;` once per psql session to use unqualified table names.

## Lab 1 — Partitioning kiosk transactions by month

**Partitioning** splits one logical table into smaller parts. PostgreSQL routes each sale by `transdate`.

```text
Insert sale into kskdb.salesheader_partition_demo
  ├── January  → kskdb.salesheader_jan
  └── February → kskdb.salesheader_feb
```

**Why it helps.** A January report can skip February. This is called **partition pruning**.

**ADM reports.** Query the parent table with a date filter. PostgreSQL chooses which partitions to scan.

Run [salesheader.sql](labs/salesheader.sql) to set up the shared parent table, `kskdb.salesheader_partition_demo`, and move any existing lab rows into `kskdb`, then run [monthly-sales.sql](labs/partitioning/monthly-sales.sql) to create the partitions and load the sample sales. Use PowerShell from the project root with Docker Desktop running.

```powershell
docker compose up -d postgres
Get-Content -Raw .\labs\salesheader.sql | docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U lab -d retail_kiosk_lab
Get-Content -Raw .\labs\partitioning\monthly-sales.sql | docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U lab -d retail_kiosk_lab
```

Run both setup scripts in order. The parent table, monthly partitions, and sample sales persist after the session ends. The script seeds four sample sales on a fresh setup. The January partition query returns January 10 (20.00) and January 31 (30.00).

## Lab 2 — Replication for kiosk sales reporting

**Replication** maintains a copy of the primary database on another server. A **read replica** serves read queries using that copy.

```text
Kiosk checkout   → Primary database → Saves sales
                   Primary database → Copies changes to read replica
ADM sales report → Read replica     → Reads sales
```

**Why it helps.** Running reports on the replica leaves more capacity on the primary for checkout writes.

**ADM reports.** A new sale may take a moment to appear. This delay is called **replication lag**.

## Lab 3 — Sharding kiosk transactions by location

**Sharding** distributes transactions across database servers. In this example, `location_id` is the **shard key**. It tells the application where to save each sale.

```text
Locations A and B → Shard 1 → Saves their transactions
Locations C and D → Shard 2 → Saves their transactions
```

**Why it helps.** Checkout writes and storage are spread across servers. A very busy location can still overload its shard.

**ADM reports.** A report for Location A reads from Shard 1. A report for all locations reads both shards and combines their totals. This is called **scatter-gather**.

## Lab 4 — Indexing ADM transaction search

Run the partitioning setup first so `kskdb.salesheader_partition_demo` and its sample sales exist. Run the query below in `psql` before adding the index.

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT transid, location, transdate, total
FROM kskdb.salesheader_partition_demo
WHERE location = '101'
  AND transdate >= TIMESTAMP '2026-01-01'
  AND transdate <  TIMESTAMP '2026-02-01'
ORDER BY transdate;
```

From PowerShell, apply [index.sql](labs/indexing/index.sql).

```powershell
Get-Content -Raw .\labs\indexing\index.sql | docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U lab -d retail_kiosk_lab
```

In `psql`, run `\d kskdb.salesheader_partition_demo` to verify the index on `(location, transdate)` and repeat the query. Both plans should return one matching sale. PostgreSQL may use a sequential scan with the four sample sales.

To see index usage, run the following in the same `psql` session, repeat the query above, then run `ROLLBACK;` to remove the test rows.

```sql
BEGIN;

INSERT INTO kskdb.salesheader_partition_demo (transid, transdate, location, total)
SELECT 'INDEX-DEMO-' || n, TIMESTAMP '2026-01-15', '999', 20.00
FROM generate_series(1, 50000) AS test(n);

ANALYZE kskdb.salesheader_jan;
```

Look for an index-based scan and an `Index Cond` for the location and date range.

## Kafka Lab 1 — Kiosk sales with a transactional outbox

Checkout saves one header in `kskdb.salesheader`, a JDBC batch of line items in `kskdb.salesitem`, and one `SaleCompleted` event in `kskdb.kiosk_sale_outbox` in one PostgreSQL transaction. Each line item links to its header by `sale_id` and defaults to quantity 1. On startup, the schema migrates existing sales and backfills line items for legacy single-SKU sales. The outbox publisher sends pending events to local Kafka using `saleId` as the key. It sets `published_at` after Kafka acknowledges the send.

```mermaid
flowchart LR
    Request["POST /sales"] --> Header
    subgraph Checkout["Checkout PostgreSQL transaction"]
        Header["Insert 1 sale header"] --> Items["Batch-insert line items"]
        Items --> Event["Insert 1 SaleCompleted outbox event"]
        Event --> Commit["Commit"]
    end
    Commit --> Response["201 Created"]
    Commit --> Pending["Committed outbox row"]
    Pending --> Publisher["Outbox publisher"]
    Publisher -->|"Publish using sale ID as key"| Kafka["Kafka SaleEvents"]
    Kafka -.->|"Broker acknowledgment"| Published["Publisher sets published_at"]
    Kafka --> ADM["ADM reporting"]
    Kafka --> Receipts["Receipt delivery"]
    Kafka --> Inventory["Inventory consumer"]
    subgraph Stock["Inventory PostgreSQL transaction"]
        Claim{"Can insert event ID?"}
        Claim -->|"New event ID"| Deduct["Deduct stock for all SKUs"]
        Deduct --> Done["Commit deductions and event ID"]
        Claim -->|"Already processed"| Skip["Skip deductions"]
    end
    Inventory --> Claim
```

Each event lands in one partition. Each consumer group tracks its own offset per partition. ADM reporting and email or SMS delivery are simulated with logs. The inventory consumer updates stock in PostgreSQL.

### Run the demo

```powershell
docker compose up -d postgres redis kafka
.\mvnw.cmd spring-boot:run
```

Send **POST http://localhost:8080/sales** in Bruno with a JSON body.

```json
{
  "amount": 20.00,
  "itemSku": "SANDWICH",
  "receiptType": "EMAIL"
}
```

1. **Fan-out.** Expect `201 Created` with a `saleId`. All three consumers log the same sale, partition, and offset.
2. **Receipt catch-up.** Send `POST /kafka-demo/receipts/stop`, then submit another sale. ADM and inventory still log it. Send `POST /kafka-demo/receipts/start` and verify receipts logs the missed sale.
3. **Outbox recovery.** Keep Spring Boot and PostgreSQL running. Run `docker compose stop kafka` and submit a sale. It returns `201` and its outbox row has a blank `published_at`. Run `docker compose start kafka` and check again. The same outbox row now has a timestamp.

Run this query before and after restarting Kafka. Replace `<saleId>` with the ID returned by checkout.

```powershell
docker compose exec postgres psql -U lab -d retail_kiosk_lab -c "SELECT sale_id, event_id, published_at FROM kskdb.kiosk_sale_outbox WHERE sale_id = '<saleId>';"
```

### Multi-item checkout

Send `POST /sales` with `itemSkus` to save several line items under one sale ID. Each list entry represents one unit. For this example, check that inventory has at least five sandwiches.

```json
{
  "amount": 25.00,
  "itemSkus": ["SANDWICH", "SANDWICH", "SANDWICH", "SANDWICH", "SANDWICH"],
  "receiptType": "EMAIL"
}
```

Use the returned sale ID in this SQL query.

```sql
SELECT
    (SELECT count(*) FROM kskdb.salesheader WHERE sale_id = '<saleId>') AS headers,
    (SELECT count(*) FROM kskdb.salesitem WHERE sale_id = '<saleId>') AS items,
    (SELECT count(*) FROM kskdb.kiosk_sale_outbox WHERE sale_id = '<saleId>') AS events;
```

Expect **1 header, 5 items, and 1 event**. After `STOCK_DEDUCTED`, stock should be five units lower. Replay the original event using its sale ID in Lab 2 and check that stock stays at the same quantity.

## Kafka Lab 2 — Idempotent inventory consumer

The inventory consumer records the `eventId` in `kskdb.kiosk_inventory_processed_events` and applies all stock deductions to `kskdb.kiosk_inventory` in one PostgreSQL transaction. An existing event ID skips the deduction. A failed deduction rolls back the event ID insert so a retry can still apply it.

Submit a `SANDWICH` sale using the Lab 1 request and wait for `STOCK_DEDUCTED`. Copy the returned sale ID. In PowerShell, republish its original outbox payload to keep the same `eventId` and Kafka key.

```powershell
$saleId = '<saleId>'
$payload = docker compose exec -T postgres psql -U lab -d retail_kiosk_lab -At -c "SELECT payload::text FROM kskdb.kiosk_sale_outbox WHERE sale_id = '$saleId';"
if ($LASTEXITCODE -ne 0 -or -not $payload) { throw 'Could not read the outbox event.' }
"${saleId}:$payload" | docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic SaleEvents --property parse.key=true --property key.separator=:
```

Expect `DUPLICATE_SKIPPED` for the same event ID at a new offset. Check stock before checkout, after the first delivery, and after replay. The first delivery deducts the number of units in the sale. The replay leaves that quantity unchanged.

```powershell
docker compose exec postgres psql -U lab -d retail_kiosk_lab -c "SELECT item_sku, quantity FROM kskdb.kiosk_inventory WHERE item_sku = 'SANDWICH';"
```

## Elasticsearch — Dining kiosk menu search

Elasticsearch indexes product names so customers can find menu items by partial or misspelled names.

1. **Start the services.** Docker Compose runs Elasticsearch on `127.0.0.1:9200` alongside the existing app services.

   ```powershell
   docker compose up -d postgres redis kafka elasticsearch
   ```

2. **Load the menu.** Once Elasticsearch responds on port 9200, run Spring Boot with the `menu-search` profile. At startup, Java reads three sample products from `kskdb.products` and loads them into the `menu-items` index using their product IDs as document IDs.

   ```powershell
   .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=menu-search"
   ```

   In IntelliJ, use `--spring.profiles.active=menu-search` in **Program arguments**. Look for `run: Indexed 3 products in menu-items.` in the startup log.

3. **Search from your browser.** The Java API sends the search text to Elasticsearch and returns the matching product names as JSON.

   | Try | Expected result |
   | --- | --- |
   | [`q=san`](http://localhost:8080/api/menu/search?q=san) | Turkey Sandwich and Grilled Chicken Sandwich via autocomplete |
   | [`q=chickent`](http://localhost:8080/api/menu/search?q=chickent) | Grilled Chicken Sandwich via fuzzy matching |

The service tries autocomplete first and falls back to fuzzy matching when there are no results. The logs show which search path found the items.

## URL Shortener Lab 1 — Redis counter and cache-aside

A short link maps a Base62 code to an original URL. Redis allocates an ID on creation and caches the destination on reads. PostgreSQL stores the mapping in `kskdb.short_urls`.

    Create: POST /urls → Redis INCR → Base62 → PostgreSQL → 201 Created
    Open:   GET /{code} → Redis cache → PostgreSQL on a miss → 302 Found

1. Run `docker compose up -d postgres redis kafka`. Start the Spring Boot app with its default profile. Startup creates the table from `schema.sql`.
2. In Bruno, send `POST http://localhost:8080/urls` with this JSON body.

   ```json
   {"original_url": "https://example.com/"}
   ```

3. Copy `short_url` from the `201 Created` response. Send a GET to that URL in Bruno with **Automatically Follow Redirects** turned off. Expect `302 Found` and the original URL in the response's `Location` header.
4. Send the same GET again within 30 seconds. The first request logs a cache miss and queries PostgreSQL. The second logs a cache hit. After the cache TTL expires, the next request reloads the mapping from PostgreSQL.

Unknown codes return `404 Not Found`. To test expiry, include a future UTC `expires_at` when creating a link. The cache TTL is capped by the link's remaining lifetime. Opening a known expired link returns `410 Gone`.

## Redis and PostgreSQL

PostgreSQL stores the product records. Redis stores temporary copies keyed by product ID. On a cache miss, Spring Boot uses `JdbcTemplate` to query PostgreSQL and caches the result in Redis. The current PUT flow uses `@CachePut` to store the updated product in Redis after PostgreSQL updates the row. Each cache write gets a fresh TTL of 25–35 seconds. A missing product returns `404 Not Found`.

## Run locally

Install Java 21 and start Docker Desktop. From the project root, start PostgreSQL and Redis, then launch Spring Boot.

```powershell
docker compose up -d
docker compose ps
.\mvnw.cmd spring-boot:run
```

The API runs at `http://localhost:8080`. On startup, Spring Boot creates the `kskdb.products` table and seeds product `123` with the name **Mechanical Keyboard** on a fresh database.

## Try it in Bruno

Use `http://localhost:8080/products/123` for both requests. For GET, set `X-Client-Id` to a fresh test value in Bruno. Send PUT with a JSON body such as `{"name":"Wireless Keyboard"}`. Choose a different name from the current one so the change is visible.

| Request | Expected result |
| --- | --- |
| GET with an empty cache | `200 OK` with the product. The log shows a cache miss and a SQL SELECT. |
| Repeat GET within 25 seconds | Same product with no new SQL SELECT. |
| PUT within 25 seconds of filling the cache | `204 No Content`. The app updates PostgreSQL and refreshes the Redis entry. |
| GET immediately after PUT | `200 OK` with the new name and no new SQL SELECT. |
| Repeat GET within 25 seconds | The updated product comes from Redis. |

To test expiration separately, wait more than 35 seconds after a cache fill, then send another GET. It should query PostgreSQL again.

### Test the rate limit

Send six GET requests within 60 seconds using the same fresh `X-Client-Id`. The first five return `200 OK`. The sixth returns `429 Too Many Requests` with a `Retry-After` header in seconds.

Send a GET with a different client ID to verify that it has its own counter. The original client can send requests again after its window expires. A GET without the client header returns `400 Bad Request`. The header simulates client identity for this lab.
