package com.aghaz.orderbook.assistant;

import com.aghaz.orderbook.assistant.Assistant.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    public record Before(@NotBlank @Size(max = 500) String question, @NotBlank @Size(max = 4000) String answer) {}
    public record Question(@NotBlank @Size(max = 500) String question, @Pattern(regexp = "[A-Za-z]{1,12}") String room, @Size(max = 6) List<@Valid Before> before) {}

    private final Assistant assistant;

    public AssistantController(Assistant assistant) {
        this.assistant = assistant;
    }

    @GetMapping
    public Map<String, Boolean> state() {
        return Map.of("on", assistant.on());
    }

    @PostMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Event>> ask(@Valid @RequestBody Question q, @AuthenticationPrincipal Jwt who) {
        if (!assistant.on()) throw problem(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is not switched on here.");
        var before = q.before() == null ? List.<Turn>of() : q.before().stream().map(b -> new Turn(b.question(), b.answer())).toList();
        return assistant.ask(Long.parseLong(who.getSubject()), who.getTokenValue(), q.question(), q.room(), before)
            .map(e -> ServerSentEvent.builder(e).event(e.getClass().getSimpleName().toLowerCase()).build());
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> usedUp(Budget.UsedUp e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
    }

    private static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }
}
