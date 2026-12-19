package dev.bondflow.app.close;

/** 마감 기준(H1). 업무일 상태 컬럼 이름을 화이트리스트로 돌려준다. */
public enum Basis {
    EXECUTION("execution_close_status"),
    SETTLEMENT("settlement_close_status");

    private final String statusColumn;

    Basis(String statusColumn) {
        this.statusColumn = statusColumn;
    }

    /** business_day의 이 기준 상태 컬럼. SQL에 직접 넣으므로 enum 값으로만 만든다. */
    public String statusColumn() {
        return statusColumn;
    }

    /** 거래에서 이 기준의 마감 업무일을 고르는 컬럼. */
    public String tradeDateColumn() {
        return this == EXECUTION ? "trade_date" : "settlement_date";
    }
}
