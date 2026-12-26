package com.aghaz.orderbook.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.aghaz.orderbook.assistant.Exchange.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class BookMathTest {
    private static final Book BOOK = new Book("SALT", List.of(w(1, "12.51", 40), w(2, "12.46", 55), w(3, "12.46", 70)), List.of(w(4, "12.58", 25), w(5, "12.60", 60)), List.of(), null);

    @Test
    void tells_who_is_served_first_and_how_far_the_price_is_away() {
        var s = BookMath.standing(order(3, "BUY", "12.46"), BOOK, false);
        assertThat(s.ordersAhead()).isEqualTo(2);
        assertThat(s.quantityAhead()).isEqualTo(95);
        assertThat(s.priceIsShortBy()).isEqualByComparingTo("0.12");
        assertThat(s.whyItWaits()).isEqualTo("Nobody sells as low as 12.46. The best seller asks 12.58.");
        assertThat(BookMath.standing(order(5, "SELL", "12.60"), BOOK, false).whyItWaits()).isEqualTo("Nobody pays as much as 12.60. The best buyer pays 12.51.");
    }

    @Test
    void does_not_guess_a_place_it_cannot_see() {
        var s = BookMath.standing(order(99, "BUY", "9.00"), BOOK, false);
        assertThat(s.ordersAhead()).isNull();
        assertThat(s.quantityAhead()).isNull();
    }

    @Test
    void knows_a_paused_market_and_an_empty_side() {
        assertThat(BookMath.standing(order(3, "BUY", "12.46"), BOOK, true).whyItWaits()).contains("paused");
        assertThat(BookMath.standing(order(1, "BUY", "12.51"), new Book("SALT", BOOK.bids(), List.of(), List.of(), null), false).whyItWaits()).contains("Nobody is selling");
    }

    @Test
    void counts_a_quote_through_the_book() {
        var q = BookMath.quote(true, 100, BOOK);
        assertThat(q.tradesNow()).isEqualTo(85);
        assertThat(q.findsNobody()).isEqualTo(15);
        assertThat(q.total()).isEqualByComparingTo("1070.50"); // 25 × 12.58 + 60 × 12.60
        assertThat(q.averagePrice()).isEqualByComparingTo("12.59");
        assertThat(q.worstPrice()).isEqualByComparingTo("12.60");
    }

    private static Waiting w(long id, String price, long open) {
        return new Waiting(id, new BigDecimal(price), open);
    }

    private static Order order(long id, String side, String price) {
        return new Order(id, "SALT", side, "LIMIT", new BigDecimal(price), 70, 70, 0, "NEW", null, null);
    }
}
