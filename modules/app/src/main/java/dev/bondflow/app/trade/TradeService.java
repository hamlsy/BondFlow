package dev.bondflow.app.trade;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.bondflow.app.audit.AuditWriter;
import dev.bondflow.app.businessday.BusinessDay;
import dev.bondflow.app.businessday.BusinessDayService;
import dev.bondflow.app.close.Basis;
import dev.bondflow.app.close.CloseDao;
import dev.bondflow.app.config.BondFlowProperties;
import dev.bondflow.app.error.ApiException;
import dev.bondflow.app.trade.TradeMapper.TradeQuery;

/**
 * 거래 등록·조회·취소. 규칙: docs/proposals/week0-design-proposal.md B7·B10·I1, api/openapi.yaml.
 *
 * <p>등록과 취소는 거래일의 business_day 행을 FOR UPDATE로 잠근 뒤 입력 마감 플래그와 마감 상태를 확인한다(J6).
 * 마감 시작도 같은 행을 잠그므로, 플래그를 닫은 뒤 마감이 읽기 시작하는 사이에 거래가 끼어들지 않는다.
 */
@Service
public class TradeService {

    private final TradeMapper mapper;
    private final BusinessDayService businessDays;
    private final AuditWriter audit;
    private final CloseDao closeDao;
    private final String actor;

    public TradeService(TradeMapper mapper, BusinessDayService businessDays, AuditWriter audit,
                        BondFlowProperties properties, CloseDao closeDao) {
        this.mapper = mapper;
        this.businessDays = businessDays;
        this.audit = audit;
        this.closeDao = closeDao;
        this.actor = properties.actor();
    }

    @Transactional
    public Trade create(TradeCreateRequest req) {
        req.validate();

        TradeRefData ref = mapper.findRefData(req.portfolioId(), req.bondId());
        if (ref.portfolioStatus() == null) {
            throw ApiException.unprocessable("UNKNOWN_PORTFOLIO", "portfolio not found: " + req.portfolioId());
        }
        if (ref.bondStatus() == null) {
            throw ApiException.unprocessable("UNKNOWN_BOND", "bond not found: " + req.bondId());
        }
        if (!"ACTIVE".equals(ref.portfolioStatus())) {
            throw ApiException.unprocessable("PORTFOLIO_NOT_ACTIVE", "portfolio is " + ref.portfolioStatus());
        }
        if (!"ACTIVE".equals(ref.bondStatus())) {
            throw ApiException.unprocessable("BOND_NOT_ACTIVE", "bond is " + ref.bondStatus());
        }

        // 직접 작성(J6 잠금 순서): business_day 행을 먼저 잠근다. 마감 시작(FOR UPDATE NOWAIT)과 엇갈리지 않는다.
        BusinessDay day = businessDays.lock(req.tradeDate());
        LocalDate current = businessDays.currentBusinessDay();
        if (day == null) {
            // 캘린더 범위 밖 날짜는 현재 업무일일 수 없다
            throw ApiException.conflict("NOT_CURRENT_BUSINESS_DAY",
                    "trade date " + req.tradeDate() + " is not the current business day " + current);
        }
        if (!day.businessDay()) {
            throw ApiException.conflict("NOT_BUSINESS_DAY", req.tradeDate() + " is not a business day");
        }
        if (!req.tradeDate().equals(current)) {
            throw ApiException.conflict("NOT_CURRENT_BUSINESS_DAY",
                    "trade date " + req.tradeDate() + " is not the current business day " + current);
        }
        if (!day.intakeOpen()) {
            // O1(H5): 체결 마감에서 보류·실패된 포트폴리오는 입력 CLOSED여도 재입력할 수 있고 사유가 필수다
            if (!correctionAllowed(day, req.portfolioId())) {
                throw ApiException.conflict("INTAKE_CLOSED", "intake is closed on " + req.tradeDate());
            }
            requireReason(req.reason());
        }

        if (req.quantity() % ref.faceUnit() != 0) {
            throw ApiException.unprocessable("INVALID_QUANTITY",
                    "quantity must be a multiple of face unit " + ref.faceUnit());
        }

        LocalDate settlementDate = businessDays.settlementDate(req.tradeDate(), req.settlementCycle());
        if (req.settlementDate() != null && !req.settlementDate().equals(settlementDate)) {
            throw ApiException.unprocessable("SETTLEMENT_DATE_MISMATCH",
                    "settlement date must be " + settlementDate + " for " + req.settlementCycle());
        }

        if (mapper.existsByTradeRef(req.tradeRef())) {
            throw duplicate(req.tradeRef());
        }

        long tradeId = mapper.nextTradeId();
        Trade trade = new Trade(tradeId, req.tradeRef(), req.portfolioId(), req.bondId(), req.side(),
                req.tradeDate(), req.settlementCycle(), settlementDate, req.quantity(), req.cleanPrice(),
                null, null, "ACTIVE", null, actor, null);
        try {
            mapper.insert(trade);
        } catch (DuplicateKeyException e) {
            // 존재 확인과 INSERT 사이에 같은 trade_ref가 먼저 들어왔다. 유니크 제약이 최종 판정이다.
            throw duplicate(req.tradeRef());
        }
        Trade saved = mapper.findById(tradeId);
        audit.write("TRADE_INTAKE", Long.toString(tradeId), "CREATE", null, snapshot(saved), req.reason());
        return saved;
    }

    @Transactional(readOnly = true)
    public Trade get(long tradeId) {
        Trade trade = mapper.findById(tradeId);
        if (trade == null) {
            throw ApiException.notFound("trade not found: " + tradeId);
        }
        return trade;
    }

    @Transactional(readOnly = true)
    public Page list(LocalDate bizDate, Long portfolioId, Long bondId, String status, int page, int size) {
        if (page < 0 || size < 1 || size > 1000) {
            throw ApiException.validation(List.of(new ApiException.FieldError("page/size",
                    "page >= 0, 1 <= size <= 1000")));
        }
        if (status != null && !List.of("ACTIVE", "CANCELLED").contains(status)) {
            throw ApiException.validation(List.of(new ApiException.FieldError("status", "ACTIVE or CANCELLED")));
        }
        TradeQuery query = new TradeQuery(bizDate, portfolioId, bondId, status, (long) page * size, size);
        return new Page(mapper.search(query), page, size, mapper.count(query));
    }

    @Transactional
    public Trade cancel(long tradeId, String reason) {
        if (reason != null && reason.length() > 500) {
            throw ApiException.validation(List.of(new ApiException.FieldError("reason", "at most 500 chars")));
        }
        Trade trade = get(tradeId);
        // 직접 작성(J6 잠금 순서): business_day 행을 먼저 잠그고 거래를 바꾼다
        BusinessDay day = businessDays.lock(trade.tradeDate());
        if (!"ACTIVE".equals(trade.status())) {
            throw ApiException.conflict("TRADE_ALREADY_CANCELLED", "trade already cancelled: " + tradeId);
        }
        // O1(H5): 체결 마감에서 보류·실패된 포트폴리오의 아직 반영되지 않은 그날 거래는 취소할 수 있다(사유 필수)
        boolean correction = correctionAllowed(day, trade.portfolioId()) && !executionPosted(tradeId);
        if (!day.executionCloseNotStarted() && !correction) {
            throw ApiException.conflict("CANCEL_AFTER_CLOSE",
                    "execution close is " + day.executionCloseStatus() + " on " + trade.tradeDate());
        }
        if (!day.intakeOpen() && !correction) {
            throw ApiException.conflict("INTAKE_CLOSED", "intake is closed on " + trade.tradeDate());
        }
        if (correction && !day.intakeOpen()) {
            requireReason(reason);
        }
        if (mapper.cancel(tradeId) == 0) {
            throw ApiException.conflict("TRADE_ALREADY_CANCELLED", "trade already cancelled: " + tradeId);
        }
        Trade cancelled = mapper.findById(tradeId);
        audit.write("TRADE_INTAKE", Long.toString(tradeId), "CANCEL",
                Map.of("status", "ACTIVE"), Map.of("status", "CANCELLED"), reason);
        return cancelled;
    }

    private boolean correctionAllowed(BusinessDay day, long portfolioId) {
        return "PARTIAL".equals(day.executionCloseStatus())
                && closeDao.pendingPortfolios(day.bizDate(), Basis.EXECUTION).contains(portfolioId);
    }

    private boolean executionPosted(long tradeId) {
        Integer n = closeDao.jdbc().queryForObject("SELECT COUNT(*) FROM trade_posting WHERE trade_id = ? "
                + "AND basis = 'EXECUTION' AND posting_status = 'ACTIVE'", Integer.class, tradeId);
        return n != null && n > 0;
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("REASON_REQUIRED", "reason is required for a held portfolio correction");
        }
    }

    private static ApiException duplicate(String tradeRef) {
        return ApiException.conflict("DUPLICATE_TRADE_REF", "trade_ref already exists: " + tradeRef);
    }

    private static Map<String, Object> snapshot(Trade t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tradeRef", t.tradeRef());
        m.put("portfolioId", t.portfolioId());
        m.put("bondId", t.bondId());
        m.put("side", t.side());
        m.put("tradeDate", t.tradeDate().toString());
        m.put("settlementCycle", t.settlementCycle());
        m.put("settlementDate", t.settlementDate().toString());
        m.put("quantity", t.quantity());
        m.put("cleanPrice", t.cleanPrice().toPlainString());
        m.put("status", t.status());
        return m;
    }

    public record Page(List<Trade> items, int page, int size, long totalElements) {
    }
}
