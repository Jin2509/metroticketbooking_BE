package com.metroticket_api.metro.common;

/**
 * Trạng thái tuyến. Chỉ {@link #ACTIVE} là đang khai thác (hiện trên bản đồ, tìm đường, bán vé);
 * các trạng thái còn lại chỉ hiện trên sơ đồ tổng quát quy hoạch.
 */
public enum MetroLineStatus {
    /** Đang khai thác. */
    ACTIVE,
    /** Ngừng khai thác. */
    INACTIVE,
    /** Đang xây dựng. */
    UNDER_CONSTRUCTION,
    /** Mới nằm trong quy hoạch, chưa khởi công. Mặc định cho tuyến mới tạo. */
    PLANNED;

    public boolean operating() {
        return this == ACTIVE;
    }
}
