package com.aghaz.orderbook.marketdata.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.aghaz.orderbook.shared_contracts.messaging.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

/** Events in, public market data out, against a real PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
class MarketProjectionTest {
    static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    @Autowired MarketProjectionService projection;
    @Autowired MarketQueryService market;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void empty() {
        jdbc.execute("truncate order_book_row, trade_history");
    }

    OrderChangedEvent order(long id, String side, String price, long open, String status, long priority, int second) {
        return new OrderChangedEvent(UUID.randomUUID().toString(), id, 4711L, "CORK", side, "LIMIT", new BigDecimal(price), 100L, open, status, priority, T0, T0.plusSeconds(second));
    }

    @Test
    void showsTheBestPricesAndTheSpread() {
        projection.apply(order(1, "BUY", "83.90", 100, "NEW", 1, 1));
        projection.apply(order(2, "BUY", "83.95", 40, "PARTIALLY_FILLED", 2, 1));
        projection.apply(order(3, "SELL", "84.10", 100, "NEW", 3, 1));
        projection.apply(order(4, "SELL", "84.05", 0, "FILLED", 4, 1));
        var s = market.snapshot(" cork ");
        assertThat(s.bestBid()).isEqualByComparingTo("83.95");
        assertThat(s.bestAsk()).isEqualByComparingTo("84.10");
        assertThat(s.spread()).isEqualByComparingTo("0.15");
        assertThat(s.bids()).extracting("id").containsExactly(2L, 1L);
        assertThat(s.asks()).extracting("id").containsExactly(3L);
    }

    @Test
    void followsTheQueueOfTheTradingServiceNotTheAgeOfTheOrders() {
        projection.apply(order(1, "BUY", "83.90", 100, "NEW", 9, 5));
        projection.apply(order(2, "BUY", "83.90", 100, "NEW", 2, 1));
        assertThat(market.snapshot("CORK").bids()).extracting("id").containsExactly(2L, 1L);
    }

    @Test
    void aLateRepeatDoesNotUndoNewerNews() {
        var placed = order(1, "BUY", "83.90", 100, "NEW", 1, 1);
        projection.apply(placed);
        projection.apply(order(1, "BUY", "83.90", 0, "FILLED", 1, 2));
        projection.apply(placed);
        assertThat(market.snapshot("CORK").bids()).isEmpty();
    }

    @Test
    void aTradeDeliveredTwiceIsShownOnce() {
        var trade = new TradeExecutedEvent(UUID.randomUUID().toString(), "CORK", 1L, 2L, new BigDecimal("84.00"), 5L, T0);
        projection.apply(trade);
        projection.apply(trade);
        assertThat(market.trades("CORK")).hasSize(1);
    }

    @Test
    void neverSaysWhoPlacedAnOrder() {
        projection.apply(order(1, "BUY", "83.90", 100, "NEW", 1, 1));
        assertThat(json.writeValueAsString(market.snapshot("CORK"))).doesNotContainIgnoringCase("trader").doesNotContain("4711");
    }
}
