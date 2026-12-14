-- Thanh toán qua cổng VNPay (v2.1.0), chạy song song với chuyển khoản SePay

-- ===== 1. Phương thức VNPAY =====
ALTER TABLE payment_transaction DROP CONSTRAINT IF EXISTS payment_transaction_method_check;
ALTER TABLE payment_transaction ADD CONSTRAINT payment_transaction_method_check
    CHECK (method IN ('CASH', 'CARD', 'E_WALLET', 'BANK_TRANSFER', 'SEPAY_QR', 'VNPAY'));

ALTER TABLE parking_session DROP CONSTRAINT IF EXISTS parking_session_payment_method_check;
ALTER TABLE parking_session ADD CONSTRAINT parking_session_payment_method_check
    CHECK (payment_method IS NULL OR payment_method IN ('CASH', 'CARD', 'E_WALLET', 'BANK_TRANSFER', 'SEPAY_QR', 'VNPAY'));

-- ===== 2. Đơn thanh toán biết mình đi qua cổng nào =====
-- Đơn cũ đều là chuyển khoản SePay
ALTER TABLE payment_order ADD COLUMN method VARCHAR(20) NOT NULL DEFAULT 'SEPAY_QR'
    CHECK (method IN ('SEPAY_QR', 'VNPAY'));
-- Link sang trang thanh toán VNPay (đã ký), tạo một lần lúc đặt đơn
ALTER TABLE payment_order ADD COLUMN payment_url TEXT;
-- vnp_TransactionNo của giao dịch đã trả đơn này
ALTER TABLE payment_order ADD COLUMN gateway_txn_no VARCHAR(50);

-- ===== 3. Nhật ký kết quả VNPay báo về (IPN hoặc trang return), dùng để đối soát =====
CREATE TABLE vnpay_transaction (
    id                  UUID         PRIMARY KEY,
    txn_ref             VARCHAR(100) NOT NULL,
    transaction_no      VARCHAR(50),
    amount_vnd          BIGINT       NOT NULL,
    response_code       VARCHAR(10),
    transaction_status  VARCHAR(10),
    bank_code           VARCHAR(30),
    bank_tran_no        VARCHAR(100),
    card_type           VARCHAR(30),
    pay_date            VARCHAR(20),
    source              VARCHAR(10)  NOT NULL CHECK (source IN ('IPN', 'RETURN')),
    order_id            UUID REFERENCES payment_order (id) ON DELETE SET NULL,
    result              VARCHAR(30)  NOT NULL
        CHECK (result IN ('MATCHED', 'FAILED', 'UNMATCHED', 'AMOUNT_MISMATCH', 'NEEDS_REFUND')),
    note                VARCHAR(255),
    received_at         TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_vnpay_transaction_ref ON vnpay_transaction (txn_ref);
CREATE INDEX idx_vnpay_transaction_result ON vnpay_transaction (result, received_at DESC);
