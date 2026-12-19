package dev.bondflow.app.trade;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import dev.bondflow.app.error.ApiException;
import dev.bondflow.app.error.ApiException.FieldError;

/** POST /api/trades 요청. 형식 검증은 {@link #validate()}로 한다(400 VALIDATION_FAILED). */
public record TradeCreateRequest(
        String tradeRef,
        Long portfolioId,
        Long bondId,
        String side,
        LocalDate tradeDate,
        String settlementCycle,
        LocalDate settlementDate,
        Long quantity,
        BigDecimal cleanPrice,
        String reason) {

    private static final Pattern TRADE_REF = Pattern.compile("^[A-Za-z0-9_-]{1,40}$");
    private static final long MAX_QUANTITY = 999_999_999_999_999_999L;
    private static final BigDecimal MAX_PRICE = new BigDecimal("999999999.999");

    public void validate() {
        List<FieldError> errors = new ArrayList<>();
        if (tradeRef == null || !TRADE_REF.matcher(tradeRef).matches()) {
            errors.add(new FieldError("tradeRef", "required, 1-40 chars of [A-Za-z0-9_-]"));
        }
        if (portfolioId == null) {
            errors.add(new FieldError("portfolioId", "required"));
        }
        if (bondId == null) {
            errors.add(new FieldError("bondId", "required"));
        }
        if (side == null || !Set.of("BUY", "SELL").contains(side)) {
            errors.add(new FieldError("side", "required, BUY or SELL"));
        }
        if (tradeDate == null) {
            errors.add(new FieldError("tradeDate", "required"));
        }
        if (settlementCycle == null || !Set.of("T0", "T1").contains(settlementCycle)) {
            errors.add(new FieldError("settlementCycle", "required, T0 or T1"));
        }
        if (quantity == null || quantity < 1 || quantity > MAX_QUANTITY) {
            errors.add(new FieldError("quantity", "required, 1.." + MAX_QUANTITY));
        }
        if (cleanPrice == null || cleanPrice.signum() <= 0 || cleanPrice.compareTo(MAX_PRICE) > 0
                || cleanPrice.stripTrailingZeros().scale() > 3) {
            errors.add(new FieldError("cleanPrice", "required, > 0, <= 999999999.999, at most 3 decimals"));
        }
        if (reason != null && reason.length() > 500) {
            errors.add(new FieldError("reason", "at most 500 chars"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }
}
