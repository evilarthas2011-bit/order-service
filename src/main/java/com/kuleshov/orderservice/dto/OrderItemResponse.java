package com.kuleshov.orderservice.dto;

import java.math.BigDecimal;

public record OrderItemResponse(
        Long id,
        Long itemId,
        String itemName,
        BigDecimal price,
        int quantity
) {
}