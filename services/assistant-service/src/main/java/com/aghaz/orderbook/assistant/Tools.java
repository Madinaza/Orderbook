package com.aghaz.orderbook.assistant;

import static com.aghaz.orderbook.assistant.BookMath.money;
import static com.aghaz.orderbook.assistant.BookMath.percent;

import com.aghaz.orderbook.assistant.Exchange.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** What the assistant can look at, for one person and one question. Nothing in here can change anything. */
public class Tools {
    private static final String MATERIAL = "Symbol of the material: SALT, CORK, MARBLE, WOOL, INDIGO or COPPER";

    public record OrderLine(long id, String what, String price, long filled, long open, String state, Instant placedAt) {}
    public record Orders(long total, List<OrderLine> newest) {}
    public record OrderDetails(OrderLine order, List<Step> story, BookMath.Standing now) {}
    public record FillLine(long orderId, String what, BigDecimal price, BigDecimal total, Instant at) {}
    public record Fills(long total, List<FillLine> newest) {}
    public record Holding(String material, BigDecimal free, BigDecimal setAsideForOrders, BigDecimal lastPrice, BigDecimal worth) {}
    public record WalletNow(BigDecimal moneyFree, BigDecimal moneySetAsideForOrders, List<Holding> materials, BigDecimal worthInAll, BigDecimal worthAtTheStart, BigDecimal gainOrLoss) {}
    public record Level(BigDecimal price, long quantity, int orders) {}
    public record MarketNow(String material, String unit, boolean paused, BigDecimal lastPrice, BigDecimal percentChangeInADay, BigDecimal highInADay, BigDecimal lowInADay,
                            long quantityTradedInADay, BigDecimal gapBetweenBestPrices, List<Level> bestBuyers, List<Level> bestSellers, List<Trade> lastTrades) {}
    public record MarketLine(String material, String unit, boolean paused, BigDecimal lastPrice, BigDecimal percentChangeInADay, BigDecimal bestBuyerPays, BigDecimal bestSellerAsks) {}
    public record QuoteNow(String material, BookMath.Quote quote, boolean walletCoversIt, boolean paused) {}

    private final Exchange.View exchange;
    private final Consumer<String> onStep;
    private final Set<Long> seen = Collections.synchronizedSet(new TreeSet<>());

    public Tools(Exchange.View exchange, Consumer<String> onStep) {
        this.exchange = exchange;
        this.onStep = onStep;
    }

    /** Numbers of the orders that were looked at. An answer may only speak of these. */
    public Set<Long> seen() {
        return Set.copyOf(seen);
    }

    @Tool(description = "The person's own orders, newest first. Use it to find an order when they do not give its number.")
    public Orders orders(@ToolParam(required = false, description = MATERIAL + ". Leave out for all") String material,
                         @ToolParam(required = false, description = "true for only those that still wait") Boolean onlyWaiting) {
        onStep.accept("Looking through your orders");
        var page = exchange.orders(material == null ? null : known(material).symbol(), 50);
        var lines = page.content().stream().filter(o -> !Boolean.TRUE.equals(onlyWaiting) || waits(o)).limit(20).map(this::line).toList();
        return new Orders(Boolean.TRUE.equals(onlyWaiting) ? lines.size() : page.totalElements(), lines);
    }

    @Tool(description = "One of the person's orders: what happened to it step by step and, if it still waits, why it waits and who is served before it.")
    public OrderDetails order(@ToolParam(description = "Number of the order") long id) {
        onStep.accept("Reading order #" + id);
        Order o = exchange.order(id);
        var now = waits(o) && o.limitPrice() != null ? BookMath.standing(o, exchange.book(o.instrument()), known(o.instrument()).halted()) : null;
        return new OrderDetails(line(o), exchange.story(id), now);
    }

    @Tool(description = "What the person bought and sold, newest first, with the price of each trade.")
    public Fills trades(@ToolParam(required = false, description = MATERIAL + ". Leave out for all") String material) {
        onStep.accept("Looking through your trades");
        var page = exchange.fills(material == null ? null : known(material).symbol(), 20);
        return new Fills(page.totalElements(), page.content().stream().map(f -> {
            boolean bought = f.mySide().equals("BUY");
            long order = bought ? f.buyOrderId() : f.sellOrderId();
            seen.add(order);
            return new FillLine(order, (bought ? "Bought " : "Sold ") + f.quantity() + " " + f.instrument(), money(f.price()), money(f.price().multiply(BigDecimal.valueOf(f.quantity()))), f.executedAt());
        }).toList());
    }

    @Tool(description = "The person's wallet: money, materials, what is set aside for waiting orders, what all of it is worth and how that compares to the start.")
    public WalletNow wallet() {
        onStep.accept("Opening your wallet");
        var wallet = exchange.wallet();
        Map<String, BigDecimal> last = new HashMap<>();
        exchange.markets().forEach(m -> last.put(m.symbol(), m.day().last()));
        BigDecimal free = BigDecimal.ZERO, aside = BigDecimal.ZERO, worth = BigDecimal.ZERO;
        var materials = new ArrayList<Holding>();
        for (Balance b : wallet.balances()) {
            if (b.asset().equals("CASH")) {
                free = b.available();
                aside = b.reserved();
                worth = worth.add(free).add(aside);
                continue;
            }
            BigDecimal price = last.getOrDefault(b.asset(), BigDecimal.ZERO), value = b.available().add(b.reserved()).multiply(price);
            worth = worth.add(value);
            materials.add(new Holding(b.asset(), b.available().stripTrailingZeros(), b.reserved().stripTrailingZeros(), money(price), money(value)));
        }
        return new WalletNow(money(free), money(aside), materials, money(worth), money(wallet.openingValue()), money(worth.subtract(wallet.openingValue())));
    }

    @Tool(description = "All materials at a glance: last price, change in the last 24 hours, best prices and whether trading is paused.")
    public List<MarketLine> markets() {
        onStep.accept("Walking through all six rooms");
        var about = exchange.instruments().stream().collect(Collectors.toMap(Instrument::symbol, i -> i));
        return exchange.markets().stream().filter(m -> about.containsKey(m.symbol())).map(m -> new MarketLine(m.symbol(), about.get(m.symbol()).unit(), about.get(m.symbol()).halted(),
            money(m.day().last()), percent(m.day().open(), m.day().last()), money(m.bid()), money(m.ask()))).toList();
    }

    @Tool(description = "One material in detail: prices of the last 24 hours, the five best prices on each side and the last trades.")
    public MarketNow market(@ToolParam(description = MATERIAL) String material) {
        Instrument i = known(material);
        onStep.accept("Looking at the " + i.name().toLowerCase(Locale.ROOT) + " table");
        Book b = exchange.book(i.symbol());
        BigDecimal gap = b.bids().isEmpty() || b.asks().isEmpty() ? null : money(b.asks().getFirst().price().subtract(b.bids().getFirst().price()));
        return new MarketNow(i.symbol(), i.unit(), i.halted(), money(b.day().last()), percent(b.day().open(), b.day().last()), money(b.day().high()), money(b.day().low()), b.day().volume(), gap,
            levels(b.bids()), levels(b.asks()), b.trades().stream().limit(8).map(t -> new Trade(money(t.price()), t.quantity(), t.at())).toList());
    }

    @Tool(description = "What buying or selling an amount right now would cost or bring, counted through the waiting orders. It does not place an order.")
    public QuoteNow quote(@ToolParam(description = MATERIAL) String material, @ToolParam(description = "BUY or SELL") String side, @ToolParam(description = "How many units") long quantity) {
        if (quantity < 1) throw new IllegalArgumentException("The quantity has to be at least 1.");
        if (!side.equals("BUY") && !side.equals("SELL")) throw new IllegalArgumentException("The side is BUY or SELL.");
        Instrument i = known(material);
        boolean buys = side.equals("BUY");
        onStep.accept("Counting what " + quantity + " would " + (buys ? "cost" : "bring"));
        var quote = BookMath.quote(buys, quantity, exchange.book(i.symbol()));
        BigDecimal has = exchange.wallet().balances().stream().filter(b -> b.asset().equals(buys ? "CASH" : i.symbol())).map(Balance::available).findFirst().orElse(BigDecimal.ZERO);
        return new QuoteNow(i.symbol(), quote, has.compareTo(buys ? quote.total() : BigDecimal.valueOf(quantity)) >= 0, i.halted());
    }

    private Instrument known(String material) {
        var all = exchange.instruments();
        return all.stream().filter(i -> i.symbol().equalsIgnoreCase(material.trim())).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("There is no such material. There are: " + all.stream().map(Instrument::symbol).collect(Collectors.joining(", "))));
    }

    private OrderLine line(Order o) {
        seen.add(o.id());
        String state = switch (o.status()) {
            case "NEW" -> "waiting";
            case "PARTIALLY_FILLED" -> "partly done, the rest is waiting";
            case "FILLED" -> "done";
            case "REJECTED" -> "refused";
            default -> "cancelled" + switch (o.cancelReason() == null ? "" : o.cancelReason()) {
                case "REQUESTED" -> " by this person";
                case "NO_LIQUIDITY" -> ": nobody was left to trade the rest with";
                case "SELF_TRADE" -> ": the next order in line was their own, and nobody trades with themselves";
                default -> "";
            };
        };
        return new OrderLine(o.id(), (o.side().equals("BUY") ? "Buy " : "Sell ") + o.originalQty() + " " + o.instrument(), o.limitPrice() == null ? "the best at the time" : money(o.limitPrice()).toString(),
            o.filledQty(), o.openQty(), state, o.createdAt());
    }

    private static boolean waits(Order o) {
        return o.status().equals("NEW") || o.status().equals("PARTIALLY_FILLED");
    }

    private static List<Level> levels(List<Waiting> side) {
        var byPrice = new LinkedHashMap<BigDecimal, Level>();
        side.forEach(w -> byPrice.merge(money(w.price()), new Level(money(w.price()), w.open(), 1), (a, b) -> new Level(a.price(), a.quantity() + b.quantity(), a.orders() + 1)));
        return byPrice.values().stream().limit(5).toList();
    }
}
