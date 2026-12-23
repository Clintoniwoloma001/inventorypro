package com.inventrypro.purchasing;

/** Goods from a supplier were taken into a store. */
public record GoodsReceived(long receiptId, String receiptNo, String supplierName, long warehouseId, long branchId) {}
