package com.aghaz.orderbook.assistant;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.ai.chat.client.*;
import org.springframework.ai.chat.client.advisor.api.*;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

/**
 * Adds up what a question costs. It sits inside the loop and sees every request to the model on its own: the total that Spring AI 2.1
 * reports at the end adds up the tokens of all rounds, but takes how many of them came from the cache from the last round only.
 */
class Meter implements StreamAdvisor {
    private final Settings.Prices prices;
    private BigDecimal micros = BigDecimal.ZERO; // a dollar for a million tokens is a millionth of a dollar for one
    private int unknown;

    Meter(Settings.Prices prices) {
        this.prices = prices;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        var last = new AtomicReference<Usage>();
        add(1, BigDecimal.ZERO);
        return chain.nextStream(request).doOnNext(r -> {
            var u = r.chatResponse() == null ? null : r.chatResponse().getMetadata().getUsage();
            if (u != null && u.getTotalTokens() != null && u.getTotalTokens() > 0) last.set(u);
        }).doOnComplete(() -> { if (last.get() != null) add(-1, price(last.get())); });
    }

    /** Null as long as a request is under way, and for good if one of them broke off: then nobody knows what it did cost. */
    synchronized Long micros() {
        return unknown > 0 ? null : micros.setScale(0, RoundingMode.CEILING).longValueExact();
    }

    private synchronized void add(int open, BigDecimal price) {
        unknown += open;
        micros = micros.add(price);
    }

    private BigDecimal price(Usage u) {
        long read = Objects.requireNonNullElse(u.getCacheReadInputTokens(), 0L), write = Objects.requireNonNullElse(u.getCacheWriteInputTokens(), 0L);
        long fresh = Math.max(0, u.getPromptTokens() - read - write); // the prompt tokens include the cached ones
        return times(fresh, prices.input()).add(times(read, prices.cacheRead())).add(times(write, prices.cacheWrite())).add(times(u.getCompletionTokens(), prices.output()));
    }

    private static BigDecimal times(long tokens, BigDecimal price) {
        return price.multiply(BigDecimal.valueOf(tokens));
    }

    @Override
    public String getName() {
        return "meter";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 400; // the tool loop has 300; more is inside
    }
}
