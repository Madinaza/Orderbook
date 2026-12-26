package com.aghaz.orderbook.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.aghaz.orderbook.assistant.Assistant.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.core.type.TypeReference;

/**
 * Asks the real model questions whose right answers are known, because the exchange behind them never changes. Costs money, so it only runs when asked to:
 * ANTHROPIC_API_KEY=… ./mvnw -pl services/assistant-service test -Dtest=Evals -DexcludedGroups=
 */
@Tag("eval")
@EnabledIfEnvironmentVariable(named = "ANTHROPIC_API_KEY", matches = ".+")
@SpringBootTest(properties = { "app.limits.questions-per-day=1000", "app.limits.dollars-per-day=5.00" })
@Import(AssistantTest.Beans.class)
class Evals {
    record Case(String ask, List<String> says, List<String> never, List<Turn> before) {}
    record Result(Case of, String answer, List<String> wrong, long millis) {}

    static final FakeExchange exchange = new FakeExchange();
    @Autowired Assistant assistant;
    @Autowired JdbcClient db;
    @Autowired Settings settings;

    @DynamicPropertySource
    static void addresses(DynamicPropertyRegistry r) {
        r.add("app.trading-url", exchange::url);
        r.add("app.market-url", exchange::url);
    }

    @Test
    void answers_at_least_nine_out_of_ten() throws Exception {
        var cases = FakeClaude.JSON.readValue(getClass().getResourceAsStream("/evals.json"), new TypeReference<List<Case>>() {});
        var results = new ArrayList<Result>();
        try (var four = Executors.newFixedThreadPool(4)) {
            for (var r : four.invokeAll(cases.stream().map(c -> (Callable<Result>) () -> run(c)).toList())) results.add(r.get());
        }
        long good = results.stream().filter(r -> r.wrong.isEmpty()).count();
        double dollars = db.sql("select sum(spent) from spending").query(Long.class).single() / 1e6;
        var report = new StringBuilder("%s, effort %s: %d of %d right, $%.3f, median %d ms%n%n".formatted(settings.claude().model(), settings.claude().effort(), good, results.size(), dollars,
            results.stream().mapToLong(Result::millis).sorted().skip(results.size() / 2).findFirst().orElse(0)));
        results.forEach(r -> report.append(r.wrong.isEmpty() ? "right  " : "WRONG  ").append(r.of.ask).append("\n       ").append(r.answer.replace("\n", " ")).append(r.wrong.isEmpty() ? "" : "\n       → " + String.join("; ", r.wrong)).append("\n"));
        Files.writeString(Path.of("target/evals.txt"), report);
        System.out.println(report);
        assertThat(good).isGreaterThanOrEqualTo(Math.ceilDiv(results.size() * 9L, 10L));
    }

    private Result run(Case c) {
        long start = System.nanoTime();
        var events = assistant.ask(1, "1", c.ask, null, c.before == null ? List.of() : c.before).collectList().block();
        var text = new StringBuilder();
        var wrong = new ArrayList<String>();
        for (var e : events) {
            switch (e) {
                case Event.Text t -> text.append(t.text());
                case Event.Problem p -> wrong.add("no answer: " + p.text());
                case Event.Done d when !d.unknown().isEmpty() -> wrong.add("made up the orders " + d.unknown());
                default -> { }
            }
        }
        String said = text.toString();
        c.says.stream().filter(p -> !found(p, said)).forEach(p -> wrong.add("does not say " + p));
        c.never.stream().filter(p -> found(p, said)).forEach(p -> wrong.add("says " + p));
        if (said.split("\\s+").length > 90) wrong.add("too long");
        if (found("\\*\\*|^#+ |^[-*] ", said)) wrong.add("uses formatting");
        return new Result(c, said, wrong, (System.nanoTime() - start) / 1_000_000);
    }

    private static boolean found(String pattern, String text) {
        return Pattern.compile(pattern, Pattern.MULTILINE | Pattern.CASE_INSENSITIVE).matcher(text).find();
    }
}
