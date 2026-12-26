package com.aghaz.orderbook.assistant;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Reads from the other services with the token of the person who asks, so they decide what may be seen. There is no way to write. */
@Component
public class Exchange {
    public record Order(long id, String instrument, String side, String orderType, BigDecimal limitPrice, long originalQty, long openQty, long filledQty,
                        String status, String cancelReason, Instant createdAt) {}
    public record Step(String message, Instant createdAt) {}
    public record Fill(long id, String instrument, long buyOrderId, long sellOrderId, BigDecimal price, long quantity, Instant executedAt, String mySide) {}
    public record Balance(String asset, BigDecimal available, BigDecimal reserved) {}
    public record Wallet(BigDecimal openingValue, List<Balance> balances) {}
    public record Instrument(String symbol, String name, String unit, boolean halted) {}
    public record Waiting(long id, BigDecimal price, long open) {}
    public record Trade(BigDecimal price, long quantity, Instant at) {}
    public record Day(BigDecimal last, BigDecimal open, BigDecimal high, BigDecimal low, long volume, long trades) {}
    public record Book(String symbol, List<Waiting> bids, List<Waiting> asks, List<Trade> trades, Day day) {}
    public record Market(String symbol, BigDecimal bid, BigDecimal ask, Day day) {}
    record Page<T>(List<T> content, long totalElements) {}

    private final RestClient trading, market;

    public Exchange(RestClient.Builder http, Settings settings) {
        trading = http.clone().baseUrl(settings.tradingUrl()).build();
        market = http.clone().baseUrl(settings.marketUrl()).build();
    }

    public View as(String token) {
        return new View(token);
    }

    public class View {
        private final String token;

        private View(String token) {
            this.token = token;
        }

        public Page<Order> orders(String instrument, int count) {
            return mine("/api/orders?size={n}&instrument={i}", new ParameterizedTypeReference<>() {}, count, instrument == null ? "" : instrument);
        }

        public Order order(long id) {
            return mine("/api/orders/{id}", new ParameterizedTypeReference<>() {}, id);
        }

        public List<Step> story(long id) {
            return mine("/api/orders/{id}/events", new ParameterizedTypeReference<>() {}, id);
        }

        public Page<Fill> fills(String instrument, int count) {
            return mine("/api/trades/mine?size={n}&instrument={i}", new ParameterizedTypeReference<>() {}, count, instrument == null ? "" : instrument);
        }

        public Wallet wallet() {
            return mine("/api/wallet", new ParameterizedTypeReference<>() {});
        }

        public List<Instrument> instruments() {
            return mine("/api/instruments", new ParameterizedTypeReference<>() {});
        }

        public Book book(String symbol) {
            return answer(() -> market.get().uri("/api/orderbook/{s}", symbol).retrieve().body(Book.class));
        }

        public List<Market> markets() {
            return answer(() -> market.get().uri("/api/markets").retrieve().body(new ParameterizedTypeReference<>() {}));
        }

        private <T> T mine(String uri, ParameterizedTypeReference<T> type, Object... values) {
            return answer(() -> trading.get().uri(uri, values).headers(h -> h.setBearerAuth(token)).retrieve().body(type));
        }
    }

    /** What these exceptions say is what the model reads, so they say nothing about addresses or causes. */
    private static <T> T answer(Supplier<T> call) {
        try {
            return call.get();
        } catch (HttpClientErrorException.NotFound e) {
            throw new IllegalArgumentException("There is no such thing, or it does not belong to this person.");
        } catch (RestClientException e) {
            throw new IllegalStateException("The exchange did not answer.");
        }
    }
}
