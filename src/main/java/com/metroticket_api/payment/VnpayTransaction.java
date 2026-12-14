package com.metroticket_api.payment;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Bản ghi gốc mỗi lần VNPay báo kết quả (IPN hoặc trang return) đã qua kiểm chữ ký. */
@Entity
@Table(name = "vnpay_transaction")
public class VnpayTransaction {

    public enum Source { IPN, RETURN }

    @Id
    private UUID id;

    @Column(name = "txn_ref", nullable = false, length = 100)
    private String txnRef;

    @Column(name = "transaction_no", length = 50)
    private String transactionNo;

    @Column(name = "amount_vnd", nullable = false)
    private long amountVnd;

    @Column(name = "response_code", length = 10)
    private String responseCode;

    @Column(name = "transaction_status", length = 10)
    private String transactionStatus;

    @Column(name = "bank_code", length = 30)
    private String bankCode;

    @Column(name = "bank_tran_no", length = 100)
    private String bankTranNo;

    @Column(name = "card_type", length = 30)
    private String cardType;

    @Column(name = "pay_date", length = 20)
    private String payDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Source source;

    @Column(name = "order_id")
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private VnpayResult result;

    @Column(length = 255)
    private String note;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    protected VnpayTransaction() {
    }

    public VnpayTransaction(Map<String, String> p, long amountVnd, Source source, Instant receivedAt) {
        this.id = UUID.randomUUID();
        this.txnRef = truncate(p.getOrDefault("vnp_TxnRef", ""), 100);
        this.transactionNo = truncate(p.get("vnp_TransactionNo"), 50);
        this.amountVnd = amountVnd;
        this.responseCode = truncate(p.get("vnp_ResponseCode"), 10);
        this.transactionStatus = truncate(p.get("vnp_TransactionStatus"), 10);
        this.bankCode = truncate(p.get("vnp_BankCode"), 30);
        this.bankTranNo = truncate(p.get("vnp_BankTranNo"), 100);
        this.cardType = truncate(p.get("vnp_CardType"), 30);
        this.payDate = truncate(p.get("vnp_PayDate"), 20);
        this.source = source;
        this.receivedAt = receivedAt;
        this.result = VnpayResult.UNMATCHED;
    }

    public VnpayTransaction resolve(VnpayResult result, UUID orderId, String note) {
        this.result = result;
        this.orderId = orderId;
        this.note = truncate(note, 255);
        return this;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public UUID getId() { return id; }
    public String getTxnRef() { return txnRef; }
    public String getTransactionNo() { return transactionNo; }
    public long getAmountVnd() { return amountVnd; }
    public String getResponseCode() { return responseCode; }
    public String getTransactionStatus() { return transactionStatus; }
    public String getBankCode() { return bankCode; }
    public String getBankTranNo() { return bankTranNo; }
    public String getCardType() { return cardType; }
    public String getPayDate() { return payDate; }
    public Source getSource() { return source; }
    public UUID getOrderId() { return orderId; }
    public VnpayResult getResult() { return result; }
    public String getNote() { return note; }
    public Instant getReceivedAt() { return receivedAt; }
}
