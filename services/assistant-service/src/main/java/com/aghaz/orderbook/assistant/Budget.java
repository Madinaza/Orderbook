package com.aghaz.orderbook.assistant;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the bill small. It works like the wallets of the exchange: the most a question should cost is set aside before it is asked,
 * so many people asking at once cannot pass the limit together. If the service stops in between, the amount stays set aside until midnight.
 */
@Component
public class Budget {
    public record Held(LocalDate day, long micros, int left) {}
    public static class UsedUp extends RuntimeException {
        UsedUp(String message) {
            super(message);
        }
    }

    private final JdbcClient db;
    private final int perPerson;
    private final long perDay, perQuestion;
    private final Clock clock = Clock.systemUTC();

    public Budget(JdbcClient db, Settings settings) {
        this.db = db;
        perPerson = settings.limits().questionsPerDay();
        perDay = micros(settings.limits().dollarsPerDay());
        perQuestion = micros(settings.limits().heldPerQuestion());
        if (perQuestion > perDay) throw new IllegalArgumentException("One question may not cost more than a day");
    }

    @Transactional
    public Held take(long trader) {
        LocalDate day = LocalDate.now(clock);
        int asked = db.sql("""
            insert into asked values (?, ?, 1) on conflict (day, trader_id) do update set questions = asked.questions + 1 where asked.questions < ? returning questions""")
            .params(day, trader, perPerson).query(Integer.class).optional().orElseThrow(() -> new UsedUp("You have asked your " + perPerson + " questions for today. Come back tomorrow."));
        int held = db.sql("""
            insert into spending values (?, ?, 0) on conflict (day) do update set held = spending.held + excluded.held where spending.held + spending.spent + excluded.held <= ?""")
            .params(day, perQuestion, perDay).update();
        if (held == 0) throw new UsedUp("The assistant has answered enough for today. It is back tomorrow."); // also gives the person's question back
        return new Held(day, perQuestion, perPerson - asked);
    }

    /** Null means that nobody knows what the question did cost; then all of it counts. */
    public void settle(Held held, Long micros) {
        db.sql("update spending set held = held - ?, spent = spent + ? where day = ?").params(held.micros(), micros == null ? held.micros() : micros, held.day()).update();
    }

    private static long micros(BigDecimal dollars) {
        return dollars.movePointRight(6).longValueExact();
    }
}
