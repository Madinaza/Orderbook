package com.aghaz.orderbook.assistant;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Speaks the streaming format of the Messages API and gives the replies a test has lined up. No key, no cost, and the requests can be read. */
class FakeClaude implements AutoCloseable {
    static final JsonMapper JSON = new JsonMapper();
    final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    final Deque<Reply> replies = new ConcurrentLinkedDeque<>();
    private final HttpServer server;

    record Reply(int status, String body) {}

    FakeClaude() {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/v1/messages", x -> {
            requests.add(JSON.readTree(x.getRequestBody().readAllBytes()));
            Reply r = Objects.requireNonNullElse(replies.poll(), new Reply(400, "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"no reply lined up\"}}"));
            x.getResponseHeaders().set("Content-Type", r.status == 200 ? "text/event-stream" : "application/json");
            byte[] out = r.body.getBytes();
            x.sendResponseHeaders(r.status, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Thinks, then asks for a tool. */
    FakeClaude looks(String tool, String input) {
        return reply("tool_use", thinking() + block(1, "{\"type\":\"tool_use\",\"id\":\"toolu_" + tool + "\",\"name\":\"" + tool + "\",\"input\":{}}",
            "{\"type\":\"input_json_delta\",\"partial_json\":" + JSON.writeValueAsString(input) + "}"), 1000, 100);
    }

    FakeClaude says(String... pieces) {
        var deltas = Arrays.stream(pieces).map(p -> "{\"type\":\"text_delta\",\"text\":" + JSON.writeValueAsString(p) + "}").toArray(String[]::new);
        return reply("end_turn", block(0, "{\"type\":\"text\",\"text\":\"\"}", deltas), 1500, 50);
    }

    FakeClaude refuses() {
        return reply("refusal", "", 900, 0);
    }

    FakeClaude breaks(int status) {
        replies.add(new Reply(status, "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"secret detail\"}}"));
        return this;
    }

    void forget() {
        requests.clear();
        replies.clear();
    }

    private FakeClaude reply(String stop, String blocks, int input, int output) {
        replies.add(new Reply(200, event("message_start", "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-opus-5-6\",\"content\":[],"
            + "\"stop_reason\":null,\"stop_sequence\":null,\"usage\":{\"input_tokens\":" + input + ",\"cache_creation_input_tokens\":200,\"cache_read_input_tokens\":2000,\"output_tokens\":1}}}")
            + blocks + event("message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"" + stop + "\",\"stop_sequence\":null},\"usage\":{\"output_tokens\":" + output + "}}") + event("message_stop", "{\"type\":\"message_stop\"}")));
        return this;
    }

    private static String thinking() {
        return block(0, "{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}", "{\"type\":\"signature_delta\",\"signature\":\"signed-by-claude\"}");
    }

    private static String block(int index, String start, String... deltas) {
        var out = new StringBuilder(event("content_block_start", "{\"type\":\"content_block_start\",\"index\":" + index + ",\"content_block\":" + start + "}"));
        for (String d : deltas) out.append(event("content_block_delta", "{\"type\":\"content_block_delta\",\"index\":" + index + ",\"delta\":" + d + "}"));
        return out.append(event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":" + index + "}")).toString();
    }

    private static String event(String name, String data) {
        return "event: " + name + "\ndata: " + data + "\n\n";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
