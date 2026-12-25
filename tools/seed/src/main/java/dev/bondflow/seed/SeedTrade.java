package dev.bondflow.seed;

import java.math.BigDecimal;
import java.time.LocalDate;

public record SeedTrade(String ref, int portfolioNo, int bondNo, String side, LocalDate tradeDate, String cycle,
                        LocalDate settlementDate, long quantity, BigDecimal cleanPrice) {
}
