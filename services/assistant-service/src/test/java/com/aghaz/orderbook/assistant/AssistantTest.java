package com.aghaz.orderbook.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/** From the door to the database, with a stand-in for Claude that speaks its real format. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = { "app.limits.questions-per-day=5", "app.limits.dollars-per-day=1.00", "app.claude.key=test" })
class AssistantTest {
    static final FakeExchange exchange = new FakeExchange();
    static final FakeClaude claude = new FakeClaude();

    @TestConfiguration
    static class Beans {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18-alpine");
        }

        /** The token "7" belongs to trader 7. */
        @Bean
        JwtDecoder decoder() {
            return token -> {
                if (!token.matches("\\d+")) throw new BadJwtException("no");
                return Jwt.withTokenValue(token).header("alg", "RS256").subject(token).build();
            };
        }
    }

    @DynamicPropertySource
    static void addresses(DynamicPropertyRegistry r) {
        r.add("app.trading-url", exchange::url);
        r.add("app.market-url", exchange::url);
        r.add("app.claude.url", claude::url);
    }

    @LocalServerPort int port;
    @Autowired JdbcClient db;
    @Autowired Budget budget;

    @BeforeEach
    void clean() {
        claude.forget();
        exchange.asked.clear();
        db.sql("truncate spending, asked").update();
    }

    @AfterAll
    static void stop() {
        claude.close();
        exchange.close();
    }

    @Test
    void looks_things_up_as_the_person_who_asks_and_then_answers() throws Exception {
        claude.looks("order", "{\"id\": 101}").says("Nobody sells as low as 12.46 yet, ", "so #101 waits.");
        var events = events(ask("7", "Why did my order not fill?"));

        assertThat(events).containsExactly("step Reading order #101", "text Nobody sells as low as 12.46 yet, ", "text so #101 waits.", "done [101] [] 4");
        assertThat(exchange.asked).filteredOn(a -> a.path().startsWith("/api/orders")).isNotEmpty().allMatch(a -> a.token().equals("Bearer 7"));
        assertThat(exchange.asked).filteredOn(a -> a.path().startsWith("/api/orderbook")).isNotEmpty().allMatch(a -> a.token() == null);
    }

    @Test
    void sends_what_the_model_accepts_and_gives_its_thinking_back_untouched() throws Exception {
        claude.looks("order", "{\"id\": 101}").says("It waits.");
        ask("7", "Why?");

        JsonNode first = claude.requests.get(0), second = claude.requests.get(1);
        assertThat(first.path("model").asString()).isEqualTo("claude-opus-5-6");
        assertThat(first.path("thinking").path("type").asString()).isEqualTo("adaptive");
        assertThat(first.path("output_config").path("effort").asString()).isEqualTo("medium");
        assertThat(first.has("temperature") || first.has("top_p") || first.has("top_k")).isFalse();
        assertThat(first.path("tools").values()).extracting(t -> t.path("name").asString()).containsExactlyInAnyOrder("orders", "order", "trades", "wallet", "markets", "market", "quote");
        assertThat(first.toString()).contains("cache_control");

        var messages = second.path("messages");
        var thought = messages.get(1).path("content").get(0);
        assertThat(thought.path("type").asString()).isEqualTo("thinking");
        assertThat(thought.path("signature").asString()).isEqualTo("signed-by-claude");
        assertThat(messages.get(2).path("content").get(0).path("type").asString()).isEqualTo("tool_result");
        assertThat(messages.get(2).toString()).contains("Nobody sells as low as 12.46", "ordersAhead");
        assertThat(second.path("system")).isEqualTo(first.path("system"));
        assertThat(second.path("tools")).isEqualTo(first.path("tools"));
    }

    @Test
    void points_out_an_order_that_no_tool_has_shown() throws Exception {
        claude.looks("order", "{\"id\": 101}").says("#101 waits behind #555.");
        assertThat(events(ask("7", "Why?")).getLast()).isEqualTo("done [101] [555] 4");
    }

    @Test
    void tells_the_model_when_an_order_belongs_to_somebody_else() throws Exception {
        claude.looks("order", "{\"id\": 999}").says("I cannot see #999.");
        assertThat(events(ask("7", "What about 999?")).getLast()).isEqualTo("done [] [] 4"); // the number is theirs, not made up
        assertThat(claude.requests.get(1).path("messages").get(2).toString()).contains("does not belong to this person");
    }

    @Test
    void remembers_what_was_said_before() throws Exception {
        claude.says("At 12.46.");
        ask("7", "{\"question\":\"At which price?\",\"room\":\"SALT\",\"before\":[{\"question\":\"Why does #101 wait?\",\"answer\":\"Nobody sells that low.\"}]}", true);
        var messages = claude.requests.get(0).path("messages");
        assertThat(messages.size()).isEqualTo(3);
        assertThat(messages.get(1).toString()).contains("Nobody sells that low.");
        assertThat(messages.get(2).toString()).contains("They are in the salt room.", "At which price?");
    }

    @Test
    void says_so_plainly_when_there_is_no_answer() throws Exception {
        claude.refuses();
        assertThat(events(ask("7", "Something"))).singleElement().asString().startsWith("problem I cannot help with that one");
        for (int i = 0; i < 3; i++) claude.breaks(500);
        assertThat(events(ask("7", "Something"))).singleElement().asString().startsWith("problem The assistant did not answer").doesNotContain("secret");
    }

    @Test
    void stops_a_model_that_looks_around_forever() throws Exception {
        for (int i = 0; i < 20; i++) claude.looks("markets", "{}");
        assertThat(events(ask("7", "Something")).getLast()).startsWith("problem That question needs more looking around");
        assertThat(claude.requests).hasSizeLessThan(12);
    }

    @Test
    void pays_what_all_rounds_together_did_cost() throws Exception {
        claude.looks("order", "{\"id\": 101}").says("It waits.");
        ask("7", "Why?");
        // Fresh 2500 × $4, read from the cache 4000 × $0.20, written to it 400 × $5, written by Claude 150 × $20, for a million each.
        assertThat(spending()).containsExactly(0L, 10_000L + 800 + 2_000 + 3_000);
    }

    @Test
    void counts_the_full_price_when_the_real_one_is_unknown() throws Exception {
        for (int i = 0; i < 3; i++) claude.breaks(500);
        ask("7", "Something");
        assertThat(spending()).containsExactly(0L, 200_000L);
    }

    @Test
    void gives_everybody_five_questions_a_day() throws Exception {
        for (int i = 0; i < 5; i++) {
            claude.says("Yes.");
            assertThat(ask("7", "Is it?").statusCode()).isEqualTo(200);
        }
        var sixth = ask("7", "Is it?");
        assertThat(sixth.statusCode()).isEqualTo(429);
        assertThat(sixth.body()).contains("You have asked your 5 questions for today");
        claude.says("Yes.");
        assertThat(ask("8", "Is it?").statusCode()).isEqualTo(200);
    }

    @Test
    void many_at_once_cannot_pass_the_daily_limit_together() throws Exception {
        try (var people = Executors.newVirtualThreadPerTaskExecutor()) {
            var tries = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 40; i++) {
                long trader = i;
                tries.add(people.submit(() -> {
                    try {
                        budget.take(trader);
                        return true;
                    } catch (Budget.UsedUp e) {
                        return false;
                    }
                }));
            }
            int allowed = 0;
            for (var t : tries) if (t.get()) allowed++;
            assertThat(allowed).isEqualTo(5); // a dollar holds five questions of 20 cents
        }
        assertThat(db.sql("select count(*) from asked").query(Integer.class).single()).isEqualTo(5); // the others got their question back
    }

    @Test
    void wants_a_sign_in_and_a_sensible_question() throws Exception {
        assertThat(ask(null, "Why?").statusCode()).isEqualTo(401);
        assertThat(ask("7", "").statusCode()).isEqualTo(400);
        assertThat(ask("7", "x".repeat(501)).statusCode()).isEqualTo(400);
        assertThat(claude.requests).isEmpty();
        assertThat(spending()).isEmpty();
    }

    @Test
    void offers_the_same_tools_to_other_programs_and_only_to_look() throws Exception {
        assertThat(mcp(null, "tools/list", "{}").statusCode()).isEqualTo(401);
        var tools = rpc(mcp("7", "tools/list", "{}")).path("result").path("tools");
        assertThat(tools.values()).hasSize(7).allMatch(t -> t.path("annotations").path("readOnlyHint").asBoolean());

        var calls = new ArrayList<Future<HttpResponse<String>>>();
        try (var people = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 1; i <= 20; i++) {
                String who = String.valueOf(i);
                calls.add(people.submit(() -> mcp(who, "tools/call", "{\"name\":\"trades\",\"arguments\":{}}")));
            }
            for (var c : calls) assertThat(rpc(c.get()).path("result").path("content").get(0).path("text").asString()).contains("Sold 5 INDIGO");
        }
        assertThat(exchange.asked).filteredOn(a -> a.path().equals("/api/trades/mine")).extracting(FakeExchange.Asked::token).doesNotHaveDuplicates().hasSize(20); // nobody got another one's token

        var wrong = rpc(mcp("7", "tools/call", "{\"name\":\"market\",\"arguments\":{\"material\":\"GOLD\"}}")).path("result");
        assertThat(wrong.path("isError").asBoolean()).isTrue();
        assertThat(wrong.toString()).contains("There is no such material. There are: SALT, CORK, WOOL, INDIGO");
        assertThat(claude.requests).isEmpty();
    }

    private HttpResponse<String> ask(String token, String question) throws Exception {
        return ask(token, FakeClaude.JSON.writeValueAsString(Map.of("question", question)), true);
    }

    private HttpResponse<String> ask(String token, String body, boolean json) throws Exception {
        return post("/api/assistant", token, body, "text/event-stream");
    }

    private HttpResponse<String> mcp(String token, String method, String params) throws Exception {
        return post("/api/mcp", token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}", "application/json, text/event-stream");
    }

    private HttpResponse<String> post(String path, String token, String body, String accept) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json").header("Accept", accept).POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) b.header("Authorization", "Bearer " + token);
        try (var http = HttpClient.newHttpClient()) {
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static JsonNode rpc(HttpResponse<String> r) {
        return FakeClaude.JSON.readTree(r.body());
    }

    private List<Long> spending() {
        return db.sql("select held, spent from spending").query((rs, n) -> List.of(rs.getLong(1), rs.getLong(2))).list().stream().flatMap(List::stream).toList();
    }

    private static List<String> events(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return Arrays.stream(r.body().split("\n\n")).filter(e -> !e.isBlank()).map(e -> {
            String name = e.lines().filter(l -> l.startsWith("event:")).findFirst().orElseThrow().substring(6);
            var data = FakeClaude.JSON.readTree(e.lines().filter(l -> l.startsWith("data:")).findFirst().orElseThrow().substring(5));
            return name + " " + (name.equals("done") ? data.path("orders") + " " + data.path("unknown") + " " + data.path("left") : data.path("text").asString());
        }).toList();
    }
}
