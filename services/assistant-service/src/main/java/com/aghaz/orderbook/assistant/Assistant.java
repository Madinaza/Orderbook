package com.aghaz.orderbook.assistant;

import com.anthropic.models.messages.OutputConfig;
import io.micrometer.observation.ObservationRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** Answers one question: lets Claude look things up, passes on what it says, and pays. */
@Service
public class Assistant {
    /** Earlier questions come from the browser as plain text. The service keeps no conversations. */
    public record Turn(String question, String answer) {}

    public sealed interface Event {
        record Step(String text) implements Event {}
        record Text(String text) implements Event {}
        /** orders: those the answer names. unknown: those it names although neither a tool nor the question has shown them. */
        record Done(List<Long> orders, List<Long> unknown, int left) implements Event {}
        record Problem(String text) implements Event {}
    }

    private static class TooMuchLooking extends RuntimeException {}

    private static final Logger log = LoggerFactory.getLogger(Assistant.class);
    private static final Pattern ORDER = Pattern.compile("#(\\d{1,18})"), NUMBER = Pattern.compile("\\d{1,18}");

    private final ChatClient claude;
    private final Exchange exchange;
    private final Budget budget;
    private final Settings.Prices prices;

    public Assistant(Settings settings, Exchange exchange, Budget budget, ToolCallingManager tools, ObservationRegistry observations, @Value("classpath:clerk.txt") Resource clerk) {
        this.exchange = exchange;
        this.budget = budget;
        var c = settings.claude();
        prices = c.prices();
        claude = c.key() == null || c.key().isBlank() ? null : ChatClient.builder(AnthropicChatModel.builder().observationRegistry(observations)
            .options(AnthropicChatOptions.builder().apiKey(c.key()).baseUrl(c.url()).model(c.model()).maxTokens(c.maxTokens())
                .thinkingAdaptive().effort(OutputConfig.Effort.of(c.effort()))
                // Every look at the exchange sends the whole conversation again; the part that was sent before costs a twentieth.
                .cacheOptions(AnthropicCacheOptions.builder().strategy(AnthropicCacheStrategy.CONVERSATION_HISTORY).cacheToolResults(true).build())
                .build())
            .build(), observations, null, null, ToolCallingAdvisor.builder().toolCallingManager(tools)) // this manager knows the limits of application.yml
            .defaultSystem(clerk).build();
    }

    public boolean on() {
        return claude != null;
    }

    public Flux<Event> ask(long trader, String token, String question, String room, List<Turn> before) {
        var held = budget.take(trader);
        var steps = Sinks.many().unicast().<Event>onBackpressureBuffer();
        var tools = new Tools(exchange.as(token), step -> steps.tryEmitNext(new Event.Step(step)));
        var said = new StringBuilder();
        var reason = new AtomicReference<FinishReasonCategory>();
        var meter = new Meter(prices);

        var messages = new ArrayList<Message>();
        before.forEach(t -> {
            messages.add(new UserMessage(t.question()));
            messages.add(new AssistantMessage(t.answer()));
        });
        messages.add(new UserMessage("(It is " + Instant.now().truncatedTo(ChronoUnit.MINUTES) + "." + (room == null ? "" : " They are in the " + room.toLowerCase(Locale.ROOT) + " room.") + ")\n" + question));

        Flux<Event> answer = claude.prompt().messages(messages).tools(tools).advisors(meter).stream().chatResponse()
            .filter(r -> r.getResult() != null)
            .doOnNext(r -> {
                var end = r.getResult().getMetadata();
                if (ToolCallLimitExceededException.FINISH_REASON.equals(end.getFinishReason())) throw new TooMuchLooking(); // Spring AI ends the loop with a text of its own
                if (end.getFinishReason() != null) reason.set(end.getFinishReasonCategory());
            })
            .mapNotNull(r -> r.getResult().getOutput().getText())
            .filter(t -> !t.isEmpty()).doOnNext(said::append)
            .<Event>map(Event.Text::new)
            .concatWith(Mono.fromSupplier(() -> end(question, said.toString(), tools.seen(), reason.get(), held.left())))
            .onErrorResume(e -> Mono.just(new Event.Problem(sorry(e))));
        var paid = new AtomicBoolean();
        return Flux.merge(steps.asFlux(), answer.doFinally(x -> steps.tryEmitComplete())) // also when the reader leaves early
            .doFinally(x -> { if (paid.compareAndSet(false, true)) budget.settle(held, meter.micros()); });
    }

    private static Event end(String question, String said, Set<Long> seen, FinishReasonCategory reason, int left) {
        if (reason == FinishReasonCategory.FILTERED) return new Event.Problem("I cannot help with that one. Try to ask it in another way.");
        if (reason == FinishReasonCategory.TRUNCATED) return new Event.Problem("That answer became too long and stops here. Try a narrower question.");
        if (said.isBlank()) return new Event.Problem("No answer came back. Try to ask it in another way.");
        var named = ORDER.matcher(said).results().map(m -> Long.valueOf(m.group(1))).distinct().toList();
        var given = NUMBER.matcher(question).results().map(m -> Long.valueOf(m.group())).toList(); // "I cannot see #999" is a fine answer to a question about 999
        return new Event.Done(named.stream().filter(seen::contains).toList(), named.stream().filter(n -> !seen.contains(n) && !given.contains(n)).toList(), left);
    }

    private static String sorry(Throwable e) {
        if (e instanceof TooMuchLooking) return "That question needs more looking around than I may do at once. Try a narrower one.";
        log.warn("The question was not answered: {}", e.toString());
        return "The assistant did not answer. Try again in a moment.";
    }
}
