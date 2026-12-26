package com.aghaz.orderbook.assistant;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;

/** The trading and market services with a small world that never changes. Remembers which token asked for what. */
public class FakeExchange implements AutoCloseable {
    private static final String TIME = "\"2026-12-26T10:00:00Z\"";
    public static final Map<String, String> WORLD = new HashMap<>();
    static {
        String salt = order(101, "SALT", "BUY", "12.46", 70, 0, "NEW", null), wool = order(102, "WOOL", "SELL", null, 20, 20, "FILLED", null),
            cork = order(103, "CORK", "BUY", null, 900, 640, "CANCELLED", "NO_LIQUIDITY"), indigo = order(104, "INDIGO", "SELL", "146.50", 12, 5, "PARTIALLY_FILLED", null);
        WORLD.put("/api/orders", page(indigo, cork, wool, salt));
        WORLD.put("/api/orders/101", salt);
        WORLD.put("/api/orders/102", wool);
        WORLD.put("/api/orders/103", cork);
        WORLD.put("/api/orders/104", indigo);
        WORLD.put("/api/orders/101/events", story("Placed: buy 70 at 12.46."));
        WORLD.put("/api/orders/102/events", story("Placed: sell 20 at the best price.", "Sold 20 at 37.87. Nothing is left."));
        WORLD.put("/api/orders/103/events", story("Placed: buy 900 at the best price.", "Bought 640 at 83.90. 260 to go.", "Cancelled: nobody is left to trade with."));
        WORLD.put("/api/orders/104/events", story("Placed: sell 12 at 146.50.", "Sold 5 at 146.50. 7 to go."));
        WORLD.put("/api/trades/mine", page(fill(9, "INDIGO", 88, 104, "146.50", 5, "SELL"), fill(8, "CORK", 103, 77, "83.90", 640, "BUY"), fill(7, "WOOL", 66, 102, "37.87", 20, "SELL")));
        WORLD.put("/api/wallet", """
            {"openingValue":80210.20,"balances":[{"asset":"CASH","available":9127.80,"reserved":872.20},{"asset":"SALT","available":400,"reserved":0},
             {"asset":"CORK","available":700,"reserved":0},{"asset":"WOOL","available":111,"reserved":0},{"asset":"INDIGO","available":22,"reserved":7}]}""");
        WORLD.put("/api/instruments", """
            [{"symbol":"SALT","name":"Salt","unit":"sack","halted":false},{"symbol":"CORK","name":"Cork","unit":"bale","halted":false},{"symbol":"WOOL","name":"Wool","unit":"fleece","halted":false},
             {"symbol":"INDIGO","name":"Indigo","unit":"kilo","halted":true}]""");
        WORLD.put("/api/markets", """
            [{"symbol":"SALT","bid":12.51,"ask":12.58,"day":%s},{"symbol":"CORK","bid":83.40,"ask":83.70,"day":%s},{"symbol":"WOOL","bid":38.10,"ask":38.20,"day":%s},{"symbol":"INDIGO","bid":146.00,"ask":146.50,"day":%s}]"""
            .formatted(day("12.55", "12.30"), day("83.50", "84.00"), day("38.13", "38.13"), day("146.50", "145.00")));
        WORLD.put("/api/orderbook/SALT", book("SALT", "[[21,12.51,40],[22,12.51,30],[23,12.46,55],[101,12.46,70],[24,12.40,90]]", "[[31,12.58,25],[32,12.60,60],[33,12.66,100]]", day("12.55", "12.30")));
        WORLD.put("/api/orderbook/CORK", book("CORK", "[[41,83.40,60]]", "[[51,83.70,40]]", day("83.50", "84.00")));
        WORLD.put("/api/orderbook/WOOL", book("WOOL", "[[61,38.10,30]]", "[]", day("38.13", "38.13")));
        WORLD.put("/api/orderbook/INDIGO", book("INDIGO", "[[71,146.00,20]]", "[[104,146.50,7]]", day("146.50", "145.00")));
    }

    public record Asked(String path, String token) {}
    public final List<Asked> asked = new CopyOnWriteArrayList<>();
    private final HttpServer server;

    public FakeExchange() {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", x -> {
            String path = x.getRequestURI().getPath();
            asked.add(new Asked(path, x.getRequestHeaders().getFirst("Authorization")));
            String body = WORLD.get(path);
            byte[] out = (body == null ? "{}" : body).getBytes();
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(body == null ? 404 : 200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private static String order(long id, String what, String side, String price, long quantity, long filled, String status, String reason) {
        return """
            {"id":%d,"instrument":"%s","side":"%s","orderType":"%s","limitPrice":%s,"originalQty":%d,"openQty":%d,"filledQty":%d,"status":"%s","cancelReason":%s,"createdAt":%s}"""
            .formatted(id, what, side, price == null ? "MARKET" : "LIMIT", price, quantity, status.equals("CANCELLED") ? 0 : quantity - filled, filled, status, reason == null ? null : '"' + reason + '"', TIME);
    }

    private static String fill(long id, String what, long buy, long sell, String price, long quantity, String side) {
        return """
            {"id":%d,"instrument":"%s","buyOrderId":%d,"sellOrderId":%d,"price":%s,"quantity":%d,"executedAt":%s,"mySide":"%s"}""".formatted(id, what, buy, sell, price, quantity, TIME, side);
    }

    private static String story(String... steps) {
        return "[" + String.join(",", Arrays.stream(steps).map(s -> "{\"message\":\"" + s + "\",\"createdAt\":" + TIME + "}").toList()) + "]";
    }

    private static String page(String... of) {
        return "{\"content\":[" + String.join(",", of) + "],\"totalElements\":" + of.length + "}";
    }

    private static String day(String last, String open) {
        return "{\"last\":" + last + ",\"open\":" + open + ",\"high\":" + last + ",\"low\":" + open + ",\"volume\":500,\"trades\":40}";
    }

    private static String book(String symbol, String bids, String asks, String day) {
        String shape = "\\[(\\d+),([\\d.]+),(\\d+)\\]", order = "{\"id\":$1,\"price\":$2,\"open\":$3}";
        return "{\"symbol\":\"" + symbol + "\",\"bids\":" + bids.replaceAll(shape, order) + ",\"asks\":" + asks.replaceAll(shape, order) + ",\"trades\":[{\"price\":12.55,\"quantity\":15,\"at\":" + TIME + "}],\"day\":" + day + "}";
    }
}
