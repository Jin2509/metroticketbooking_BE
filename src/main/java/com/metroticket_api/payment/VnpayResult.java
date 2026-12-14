package com.metroticket_api.payment;

/** Kết quả xử lý một lần VNPay báo kết quả giao dịch, dùng cho màn đối soát. */
public enum VnpayResult {
    /** Thanh toán thành công, đã giao vé/vé tháng/lượt gửi xe. */
    MATCHED,
    /** Khách huỷ hoặc thanh toán thất bại trên VNPay; đơn bị huỷ, chỗ giữ được nhả. */
    FAILED,
    /** Không tìm thấy đơn theo vnp_TxnRef. */
    UNMATCHED,
    /** Số tiền VNPay báo khác số tiền đơn. */
    AMOUNT_MISMATCH,
    /** Tiền đã trừ nhưng đơn không còn nhận thanh toán hoặc không kích hoạt được. Kế toán hoàn qua VNPay. */
    NEEDS_REFUND
}
