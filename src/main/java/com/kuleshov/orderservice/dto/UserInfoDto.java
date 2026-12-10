package com.kuleshov.orderservice.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record UserInfoDto(
        Long id,
        String email,
        String firstName,
        String lastName
) {
}