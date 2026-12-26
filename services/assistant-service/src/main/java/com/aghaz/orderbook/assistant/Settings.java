package com.aghaz.orderbook.assistant;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Without a key the service runs, but does not answer questions. Prices are in dollars for a million tokens. */
@ConfigurationProperties("app")
public record Settings(String tradingUrl, String marketUrl, Claude claude, Limits limits) {
    public record Claude(String key, String url, String model, String effort, int maxTokens, Prices prices) {}
    public record Prices(BigDecimal input, BigDecimal output, BigDecimal cacheRead, BigDecimal cacheWrite) {}
    /** heldPerQuestion is set aside before a question is sent, because its price is only known afterwards. */
    public record Limits(int questionsPerDay, BigDecimal dollarsPerDay, BigDecimal heldPerQuestion) {}
}
