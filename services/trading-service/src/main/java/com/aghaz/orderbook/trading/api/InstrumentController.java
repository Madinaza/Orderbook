package com.aghaz.orderbook.trading.api;

import com.aghaz.orderbook.trading.infra.repo.InstrumentRepo;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.*;

@RestController
public class InstrumentController {
    public record Instrument(String symbol, String name, String unit, BigDecimal tickSize, BigDecimal referencePrice, boolean halted) {}

    private final InstrumentRepo instruments;

    public InstrumentController(InstrumentRepo instruments) {
        this.instruments = instruments;
    }

    @GetMapping("/api/instruments")
    public List<Instrument> all() {
        return instruments.findAll(Sort.by("name")).stream().map(i -> new Instrument(i.getSymbol(), i.getName(), i.getUnit(), i.getTickSize(), i.getReferencePrice(), i.isHalted())).toList();
    }
}
