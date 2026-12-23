import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Usage: java simulator/Simulator.java [orders] [riders] [seconds]
 * Environment: BASE_URL, WEBHOOK_SECRET. The server needs EVAL_ENDPOINTS_ENABLED=true.
 */
public class Simulator {

    static final String BASE = env("BASE_URL", "http://localhost:8080");
    static final String SECRET = envRequired("WEBHOOK_SECRET");
    static final int CAPACITY = 2;
    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();

    static final Map<String, Set<String>> ridersPerOrder = new ConcurrentHashMap<>();
    static final Map<String, Long> readyAt = new ConcurrentHashMap<>();
    static final Map<String, Long> waitMillis = new ConcurrentHashMap<>();
    static final Map<String, String> customerOfOrder = new ConcurrentHashMap<>();
    static final Set<String> delivered = ConcurrentHashMap.newKeySet();
    static final AtomicInteger capacityViolations = new AtomicInteger();
    static final AtomicInteger errors = new AtomicInteger();
    static volatile boolean running = true;

    record Actor(String id, String token) {
    }

    static final class Rider {
        final Actor actor;
        final AtomicInteger load = new AtomicInteger();
        volatile double lat = near(12.9716);
        volatile double lng = near(77.5946);

        Rider(Actor actor) {
            this.actor = actor;
        }
    }

    public static void main(String[] args) throws Exception {
        int orders = args.length > 0 ? Integer.parseInt(args[0]) : 200;
        int riderCount = args.length > 1 ? Integer.parseInt(args[1]) : 100;
        int seconds = args.length > 2 ? Integer.parseInt(args[2]) : 120;

        var actors = send("POST", "/api/eval/actors", null, ("{\"riders\":%d,\"restaurants\":10,"
                + "\"customers\":50,\"near\":{\"lat\":12.9716,\"lng\":77.5946},\"rider_capacity\":%d}")
                .formatted(riderCount, CAPACITY), Map.of());
        if (actors.statusCode() != 200) {
            throw new IllegalStateException("Cannot create actors: " + actors.statusCode() + " " + actors.body());
        }
        String body = actors.body();
        int r = body.indexOf("\"restaurants\""), c = body.indexOf("\"customers\"");
        List<Rider> riders = actors(body.substring(0, r)).stream().map(Rider::new).toList();
        List<Actor> restaurants = actors(body.substring(r, c));
        List<Actor> customers = actors(body.substring(c));
        System.out.printf("Running %d orders, %d riders, orders spread over %d s%n", orders, riders.size(), seconds);

        long start = System.currentTimeMillis();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Rider rider : riders) {
                ping(rider);
                pool.submit(() -> pingLoop(rider));
                pool.submit(() -> offerLoop(rider, pool));
            }
            for (int i = 0; i < orders; i++) {
                Actor restaurant = restaurants.get(i % restaurants.size());
                Actor customer = customers.get(i % customers.size());
                long due = start + (long) i * seconds * 1000 / orders;
                pool.submit(() -> createOrder(due, restaurant, customer));
            }
            long deadline = start + (seconds + 180) * 1000L;
            while (delivered.size() < orders && System.currentTimeMillis() < deadline) {
                Thread.sleep(1000);
                if ((System.currentTimeMillis() - start) / 1000 % 10 == 0) {
                    System.out.printf("  assigned %d, delivered %d, errors %d%n",
                            ridersPerOrder.size(), delivered.size(), errors.get());
                }
            }
            running = false;
        }
        report(orders, start);
    }

    static void createOrder(long due, Actor restaurant, Actor customer) {
        try {
            Thread.sleep(Math.max(0, due - System.currentTimeMillis()));
            var created = send("POST", "/api/orders", customer.token(),
                    "{\"restaurant_id\":\"%s\",\"items\":[{\"name\":\"Meal\",\"quantity\":1,\"price\":100.00}]}"
                            .formatted(restaurant.id()), Map.of("Idempotency-Key", UUID.randomUUID().toString()));
            expect(created, 201);
            String id = field(created.body(), "id").getFirst();
            customerOfOrder.put(id, customer.token());

            String event = ("{\"id\":\"evt_%s\",\"type\":\"payment.succeeded\","
                    + "\"data\":{\"order_id\":\"%s\",\"amount\":100.00}}").formatted(UUID.randomUUID(), id);
            expect(send("POST", "/api/payments/webhook", null, event, Map.of("X-Signature", sign(event))), 200);
            expect(status(id, restaurant.token(), "ACCEPTED"), 200);
            readyAt.put(id, System.currentTimeMillis()); // before the call, so it is never missing
            expect(status(id, restaurant.token(), "READY"), 200);
        } catch (Exception e) {
            fail("create order", e);
        }
    }

    static void pingLoop(Rider rider) {
        while (running) {
            sleep(5000);
            try {
                ping(rider);
            } catch (Exception e) {
                fail("ping", e);
            }
        }
    }

    static void ping(Rider rider) throws Exception {
        expect(send("POST", "/api/riders/" + rider.actor.id() + "/location", rider.actor.token(),
                "{\"lat\":" + rider.lat + ",\"lng\":" + rider.lng + "}", Map.of()), 200);
    }

    static void offerLoop(Rider rider, java.util.concurrent.ExecutorService pool) {
        String base = "/api/riders/" + rider.actor.id() + "/offers";
        while (running) {
            try {
                var response = send("GET", base, rider.actor.token(), null, Map.of());
                expect(response, 200);
                List<String> offers = field(response.body(), "offer_id");
                List<String> orders = field(response.body(), "order_id");
                for (int i = 0; i < offers.size(); i++) {
                    String offer = offers.get(i), order = orders.get(i);
                    if (!customerOfOrder.containsKey(order)) { // left over from an earlier run
                        send("POST", base + "/" + offer + "/reject", rider.actor.token(), "{}", Map.of());
                        continue;
                    }
                    // Accept twice at once, as a flaky mobile network would.
                    var again = pool.submit(() -> send("POST", base + "/" + offer + "/accept",
                            rider.actor.token(), "{}", Map.of()));
                    var first = send("POST", base + "/" + offer + "/accept", rider.actor.token(), "{}", Map.of());
                    if (first.statusCode() == 200 || again.get().statusCode() == 200) {
                        assigned(rider, order);
                        pool.submit(() -> deliver(rider, order));
                    }
                }
            } catch (Exception e) {
                fail("offers", e);
            }
            sleep(1000);
        }
    }

    static void assigned(Rider rider, String order) {
        ridersPerOrder.computeIfAbsent(order, k -> ConcurrentHashMap.newKeySet()).add(rider.actor.id());
        if (rider.load.incrementAndGet() > CAPACITY) {
            capacityViolations.incrementAndGet();
        }
        waitMillis.putIfAbsent(order, System.currentTimeMillis() - readyAt.get(order));
    }

    /** Time is compressed: a trip takes about ten seconds. */
    static void deliver(Rider rider, String order) {
        try {
            move(rider, 5);
            expect(status(order, rider.actor.token(), "PICKED_UP"), 200);
            move(rider, 5);
            // Count the slot as free before the server can free it, to avoid false alarms.
            rider.load.decrementAndGet();
            expect(status(order, rider.actor.token(), "DELIVERED"), 200);
            delivered.add(order);
        } catch (Exception e) {
            fail("deliver", e);
        }
    }

    static void move(Rider rider, int steps) {
        for (int i = 0; i < steps; i++) {
            sleep(1000);
            rider.lat += ThreadLocalRandom.current().nextDouble(-0.0005, 0.0005);
            rider.lng += ThreadLocalRandom.current().nextDouble(-0.0005, 0.0005);
        }
    }

    static void report(int orders, long start) throws Exception {
        long doubles = ridersPerOrder.values().stream().filter(s -> s.size() > 1).count();
        int mismatches = 0;
        for (var entry : ridersPerOrder.entrySet()) {
            var order = send("GET", "/api/orders/" + entry.getKey(), customerOfOrder.get(entry.getKey()),
                    null, Map.of());
            if (order.statusCode() != 200 || entry.getValue().stream().noneMatch(order.body()::contains)) {
                mismatches++;
            }
        }
        List<Long> waits = waitMillis.values().stream().sorted().toList();
        System.out.printf("%nOrders %d, assigned %d, delivered %d, took %d s%n", orders, ridersPerOrder.size(),
                delivered.size(), (System.currentTimeMillis() - start) / 1000);
        if (!waits.isEmpty()) {
            System.out.printf("READY to assigned (ms): p50 %d, p95 %d, max %d%n", waits.get(waits.size() / 2),
                    waits.get((int) (waits.size() * 0.95)), waits.getLast());
        }
        System.out.printf("Double assignments %d, capacity violations %d, rider mismatches %d, errors %d%n",
                doubles, capacityViolations.get(), mismatches, errors.get());
        boolean passed = doubles == 0 && capacityViolations.get() == 0 && mismatches == 0
                && errors.get() == 0 && delivered.size() == orders;
        System.out.println(passed ? "PASS" : "FAIL");
        System.exit(passed ? 0 : 1);
    }

    static HttpResponse<String> status(String order, String token, String status) throws Exception {
        return send("POST", "/api/orders/" + order + "/status", token, "{\"status\":\"" + status + "\"}", Map.of());
    }

    static HttpResponse<String> send(String method, String path, String token, String body,
            Map<String, String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String sign(String body) throws Exception {
        long time = System.currentTimeMillis() / 1000;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal((time + "." + body).getBytes(StandardCharsets.UTF_8));
        return "t=" + time + ",v1=" + java.util.HexFormat.of().formatHex(digest);
    }

    static List<String> field(String json, String name) {
        var matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        List<String> values = new ArrayList<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    static List<Actor> actors(String json) {
        List<String> ids = field(json, "id"), tokens = field(json, "token");
        List<Actor> actors = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            actors.add(new Actor(ids.get(i), tokens.get(i)));
        }
        return actors;
    }

    static void expect(HttpResponse<String> response, int status) {
        if (response.statusCode() != status) {
            throw new IllegalStateException(response.request().uri().getPath() + " returned "
                    + response.statusCode() + " " + response.body());
        }
    }

    static void fail(String what, Exception e) {
        if (running && errors.incrementAndGet() <= 10) {
            System.out.println("ERROR (" + what + "): " + e.getMessage());
        }
    }

    static double near(double value) {
        return value + ThreadLocalRandom.current().nextDouble(-0.015, 0.015);
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    static String envRequired(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
