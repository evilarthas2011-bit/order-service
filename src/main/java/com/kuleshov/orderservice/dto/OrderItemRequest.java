package com.kuleshov.orderservice.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record OrderItemRequest(
        @NotNull(message = "Item id must not be null")
        Long itemId,

        @Positive(message = "Quantity must be positive")
        int quantity
) {
}