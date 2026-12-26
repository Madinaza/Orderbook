package com.aghaz.orderbook.assistant;

import com.aghaz.orderbook.assistant.Exchange.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** The arithmetic behind an answer. It is done here, so that the model only has to put it into words. */
final class BookMath {
    /** Where a waiting order stands. ordersAhead and quantityAhead are null when it is too deep in the book to be seen. */
    record Standing(String whyItWaits, BigDecimal bestPriceOnTheOtherSide, BigDecimal priceIsShortBy, Integer ordersAhead, Long quantityAhead) {}
    record Quote(long quantity, long tradesNow, long findsNobody, BigDecimal averagePrice, BigDecimal worstPrice, BigDecimal total) {}

    private BookMath() {}

    static Standing standing(Order order, Book book, boolean paused) {
        boolean buys = order.side().equals("BUY");
        List<Waiting> line = buys ? book.bids() : book.asks(), others = buys ? book.asks() : book.bids();
        Integer ahead = null;
        Long quantity = null;
        long sum = 0;
        for (int i = 0; i < line.size(); sum += line.get(i++).open()) {
            if (line.get(i).id() == order.id()) {
                ahead = i;
                quantity = sum;
                break;
            }
        }
        BigDecimal best = others.isEmpty() ? null : money(others.getFirst().price()), limit = money(order.limitPrice());
        BigDecimal gap = best == null ? null : buys ? best.subtract(limit) : limit.subtract(best);
        String why = paused ? "This market is paused, so nothing trades in it."
            : best == null ? "Nobody is " + (buys ? "selling" : "buying") + " at any price right now."
            : gap.signum() > 0 ? "Nobody " + (buys ? "sells as low" : "pays as much") + " as " + limit + ". The best " + (buys ? "seller asks " : "buyer pays ") + best + "."
            : "The prices meet, so it should trade at any moment.";
        return new Standing(why, best, gap == null || gap.signum() <= 0 ? null : gap, ahead, quantity);
    }

    static Quote quote(boolean buys, long quantity, Book book) {
        long left = quantity;
        BigDecimal total = BigDecimal.ZERO, worst = null;
        for (Waiting w : buys ? book.asks() : book.bids()) {
            if (left == 0) break;
            long take = Math.min(left, w.open());
            total = total.add(w.price().multiply(BigDecimal.valueOf(take)));
            worst = w.price();
            left -= take;
        }
        long now = quantity - left;
        return new Quote(quantity, now, left, now == 0 ? null : total.divide(BigDecimal.valueOf(now), 2, RoundingMode.HALF_UP), money(worst), money(total));
    }

    static BigDecimal money(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
    }

    static BigDecimal percent(BigDecimal from, BigDecimal to) {
        return from == null || to == null || from.signum() == 0 ? null : to.subtract(from).multiply(BigDecimal.valueOf(100)).divide(from, 2, RoundingMode.HALF_UP);
    }
}
