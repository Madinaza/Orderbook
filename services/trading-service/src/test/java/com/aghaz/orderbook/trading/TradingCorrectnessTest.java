package com.aghaz.orderbook.trading;

import static com.aghaz.orderbook.trading.domain.OrderStatus.*;
import static com.aghaz.orderbook.trading.domain.Side.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.aghaz.orderbook.trading.app.OrderCommandService;
import com.aghaz.orderbook.trading.domain.*;
import com.aghaz.orderbook.trading.dto.*;
import com.aghaz.orderbook.trading.infra.entity.LimitOrderEntity;
import com.aghaz.orderbook.trading.infra.repo.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/** What a market must never get wrong, checked against a real PostgreSQL. */
@SpringBootTest
@ActiveProfiles("test")
class TradingCorrectnessTest {
    @Autowired OrderCommandService orders;
    @Autowired LimitOrderRepo repo;
    @Autowired TradeFillRepo fills;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    @BeforeEach
    void empty() {
        jdbc.execute("truncate order_audit_log, trade_fill, limit_order, outbox_event restart identity cascade");
    }

    long limit(long trader, Side side, String price, long quantity) {
        return orders.place(trader, new PlaceOrderRequest("ACME", side, OrderType.LIMIT, new BigDecimal(price), quantity)).id();
    }

    LimitOrderEntity get(long id) {
        return repo.findById(id).orElseThrow();
    }

    /** The best bid must be below the best ask, or a trade was missed. */
    void assertNotCrossed() {
        var crossed = jdbc.queryForObject("""
            select count(*) from limit_order b join limit_order s on s.instrument = b.instrument and s.side = 'SELL' and s.status in ('NEW', 'PARTIALLY_FILLED')
            where b.side = 'BUY' and b.status in ('NEW', 'PARTIALLY_FILLED') and b.limit_price >= s.limit_price and b.trader_id <> s.trader_id""", Integer.class);
        assertThat(crossed).as("pairs of live orders that should have traded").isZero();
    }

    <T> List<T> together(List<Callable<T>> tasks) throws Exception {
        try (var pool = Executors.newFixedThreadPool(tasks.size())) {
            var start = new CountDownLatch(1);
            var running = tasks.stream().map(t -> pool.submit(() -> { start.await(); return t.call(); })).toList();
            start.countDown();
            var out = new ArrayList<T>();
            for (var r : running) out.add(r.get(20, TimeUnit.SECONDS));
            return out;
        }
    }

    @Test
    void theEarlierOrderAtAPriceIsServedFirstEvenAfterItWasPartlyFilled() {
        long first = limit(1, SELL, "10", 100), second = limit(2, SELL, "10", 100);
        limit(3, BUY, "10", 30);
        limit(3, BUY, "10", 70);
        assertThat(get(first).getStatus()).isEqualTo(FILLED);
        assertThat(get(second).getOpenQty()).isEqualTo(100);
    }

    @Test
    void aReplacedOrderTradesWhenItsNewPriceCrosses() {
        long ask = limit(1, SELL, "11", 50), bid = limit(2, BUY, "10", 50);
        orders.replace(2, bid, new ReplaceOrderRequest(new BigDecimal("12"), 50));
        assertThat(get(ask).getStatus()).isEqualTo(FILLED);
        assertThat(get(bid).getStatus()).isEqualTo(FILLED);
        assertThat(fills.findAll()).singleElement().satisfies(f -> assertThat(f.getPrice()).isEqualByComparingTo("11"));
        assertNotCrossed();
    }

    @Test
    void aReplacedOrderGoesToTheBackOfTheQueueAtItsNewPrice() {
        long mover = limit(1, SELL, "11", 10), waiting = limit(2, SELL, "10", 10);
        orders.replace(1, mover, new ReplaceOrderRequest(new BigDecimal("10"), 10));
        limit(3, BUY, "10", 10);
        assertThat(get(waiting).getStatus()).isEqualTo(FILLED);
        assertThat(get(mover).getOpenQty()).isEqualTo(10);
    }

    @Test
    void whatAMarketOrderCannotFillIsCancelledNotLeftOpen() {
        limit(1, SELL, "10", 30);
        var market = orders.place(2, new PlaceOrderRequest("ACME", BUY, OrderType.MARKET, null, 100));
        var saved = get(market.id());
        assertThat(saved.isLive()).isFalse();
        assertThat(saved.filledQty()).isEqualTo(30);
    }

    @Test
    void nobodyTradesWithThemselves() {
        limit(1, SELL, "10", 50);
        limit(1, BUY, "10", 50);
        assertThat(fills.findAll()).isEmpty();
    }

    @Test
    void manyBuyersAtOnceNeverBuyMoreThanThereIs() throws Exception {
        long ask = limit(1, SELL, "10", 100);
        var tasks = new ArrayList<Callable<Long>>();
        for (int i = 0; i < 12; i++) {
            long trader = 10 + i;
            tasks.add(() -> limit(trader, BUY, "10", 30));
        }
        assertThat(together(tasks)).hasSize(12);
        assertThat(get(ask).getStatus()).isEqualTo(FILLED);
        assertThat(jdbc.queryForObject("select sum(quantity) from trade_fill", Long.class)).isEqualTo(100);
        assertNotCrossed();
    }

    @RepeatedTest(5)
    void ordersThatArriveTogetherStillMeet() throws Exception {
        var tasks = new ArrayList<Callable<Long>>();
        for (int i = 0; i < 6; i++) {
            long buyer = 10 + i, seller = 20 + i;
            tasks.add(() -> limit(buyer, BUY, "10", 10));
            tasks.add(() -> limit(seller, SELL, "10", 10));
        }
        together(tasks);
        assertThat(jdbc.queryForObject("select coalesce(sum(quantity), 0) from trade_fill", Long.class)).isEqualTo(60);
        assertNotCrossed();
    }

    @Test
    void askingForLessKeepsThePlaceInTheQueue() {
        long first = limit(1, SELL, "10", 50);
        limit(2, SELL, "10", 50);
        orders.replace(1, first, new ReplaceOrderRequest(new BigDecimal("10"), 20));
        limit(3, BUY, "10", 20);
        assertThat(get(first).getStatus()).isEqualTo(FILLED);
    }

    @Test
    void aCancelledOrderRemembersWhatItFilled() {
        long ask = limit(1, SELL, "10", 100);
        limit(2, BUY, "10", 40);
        var cancelled = orders.cancel(1, ask);
        assertThat(cancelled.filledQty()).isEqualTo(40);
        assertThat(cancelled.openQty()).isZero();
        assertThat(cancelled.cancelReason()).isEqualTo("REQUESTED");
    }

    @Test
    void sendingTheSameOrderTwicePlacesItOnce() throws Exception {
        var request = new PlaceOrderRequest("ACME", BUY, OrderType.LIMIT, new BigDecimal("10"), 5, "retry-1");
        var ids = together(java.util.Collections.nCopies(6, () -> orders.place(1, request).id()));
        assertThat(ids).containsOnly(ids.getFirst());
        assertThat(repo.count()).isOne();
        assertThat(orders.place(2, request).id()).as("another trader may use the same id").isNotEqualTo(ids.getFirst());
    }

    @Test
    void aCancelAndAFillAtTheSameMomentAgree() throws Exception {
        for (int i = 0; i < 10; i++) {
            long ask = limit(1, SELL, "10", 10);
            together(List.of(() -> { try { return orders.cancel(1, ask).id(); } catch (com.aghaz.orderbook.shared_contracts.exceptions.BusinessRuleException filledFirst) { return ask; } }, () -> limit(2, BUY, "10", 10)));
            long traded = jdbc.queryForObject("select coalesce(sum(quantity), 0) from trade_fill where sell_order_id = ?", Long.class, ask);
            assertThat(get(ask).filledQty()).isEqualTo(traded);
            assertThat(get(ask).getStatus()).isEqualTo(traded == 10 ? FILLED : CANCELLED);
            empty();
        }
    }

    @Test
    void refusesWhatIsNotTradedOffTickOrHalted() {
        var refusal = org.assertj.core.api.Assertions.assertThatThrownBy(() -> orders.place(1, new PlaceOrderRequest("GOLD", BUY, OrderType.LIMIT, BigDecimal.TEN, 1)));
        refusal.hasMessage("GOLD is not traded here.");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> limit(1, BUY, "10.005", 1)).hasMessage("Prices for ACME move in steps of 0.01.");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> orders.place(1, new PlaceOrderRequest("ACME", BUY, OrderType.LIMIT, null, 1))).hasMessageContaining("Limit price is required");
        jdbc.update("update instrument set halted = true where symbol = 'ACME'");
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> limit(1, BUY, "10", 1)).hasMessage("Trading in ACME is halted.");
        } finally {
            jdbc.update("update instrument set halted = false where symbol = 'ACME'");
        }
        assertThat(orders.place(1, new PlaceOrderRequest(" acme ", BUY, OrderType.LIMIT, BigDecimal.TEN, 1)).instrument()).isEqualTo("ACME");
    }

    @Test
    void anEventExistsExactlyWhenItsChangeDoes() {
        tx.executeWithoutResult(s -> { limit(1, SELL, "10", 5); s.setRollbackOnly(); });
        assertThat(jdbc.queryForObject("select count(*) from outbox_event", Integer.class)).isZero();
        limit(1, SELL, "10", 5);
        limit(2, BUY, "10", 5);
        assertThat(jdbc.queryForList("select topic || ' ' || (payload::json ->> 'instrument') from outbox_event order by seq", String.class)).hasSize(4).filteredOn(t -> t.contains("trade")).hasSize(1);
    }
}
