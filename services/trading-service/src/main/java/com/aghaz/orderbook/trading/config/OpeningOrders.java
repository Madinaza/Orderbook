package com.aghaz.orderbook.trading.config;

import com.aghaz.orderbook.trading.app.OrderCommandService;
import com.aghaz.orderbook.trading.domain.*;
import com.aghaz.orderbook.trading.dto.PlaceOrderRequest;
import com.aghaz.orderbook.trading.infra.entity.InstrumentEntity;
import com.aghaz.orderbook.trading.infra.repo.*;
import java.math.*;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

/** Gives an empty market something to look at. Goes through the same door as everybody else's orders, so matching and events are real. */
@Component
@ConditionalOnBooleanProperty("app.seed.enabled")
public class OpeningOrders implements ApplicationRunner {
    private static final int EACH_SIDE = 14;

    private final InstrumentRepo instruments;
    private final LimitOrderRepo orders;
    private final OrderCommandService commands;

    public OpeningOrders(InstrumentRepo instruments, LimitOrderRepo orders, OrderCommandService commands) {
        this.instruments = instruments;
        this.orders = orders;
        this.commands = commands;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (orders.count() > 0) return;
        var random = new Random(7);
        for (InstrumentEntity i : instruments.findAll()) {
            for (int n = 0; n < EACH_SIDE; n++) {
                // Most orders wait close to the price, fewer further away.
                double distance = 0.001 + Math.abs(random.nextGaussian()) * 0.012;
                commands.place(1 + random.nextInt(5), order(i, Side.BUY, 1 - distance, random));
                commands.place(1 + random.nextInt(5), order(i, Side.SELL, 1 + distance, random));
            }
        }
        LoggerFactory.getLogger(OpeningOrders.class).info("Opened the market with {} orders.", orders.count());
    }

    private static PlaceOrderRequest order(InstrumentEntity i, Side side, double factor, Random random) {
        BigDecimal ticks = i.getReferencePrice().multiply(BigDecimal.valueOf(factor)).divide(i.getTickSize(), 0, RoundingMode.HALF_UP);
        return new PlaceOrderRequest(i.getSymbol(), side, OrderType.LIMIT, ticks.multiply(i.getTickSize()), 5L * (1 + random.nextInt(24)));
    }
}
