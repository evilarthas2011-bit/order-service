package com.kuleshov.orderservice;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.http.Fault;
import com.kuleshov.orderservice.dto.OrderItemRequest;
import com.kuleshov.orderservice.dto.OrderRequest;
import com.kuleshov.orderservice.entity.Item;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Order API integration: real DB + stubbed User Service")
class OrderIntegrationTest extends AbstractIntegrationTest {

    private static final String USER_JSON =
            "{\"id\":1,\"email\":\"ivan@example.com\",\"firstName\":\"Ivan\",\"lastName\":\"Petrov\"}";

    private long seedItem() {
        Item item = itemRepository.save(new Item("Laptop", new BigDecimal("999.99")));
        return item.getId();
    }

    private void stubUserByEmail() {
        WIRE.stubFor(WireMock.get(WireMock.urlPathEqualTo("/api/v1/users/by-email"))
                .withQueryParam("email", WireMock.equalTo("ivan@example.com"))
                .willReturn(WireMock.okJson(USER_JSON)));
    }

    private void stubUserById() {
        WIRE.stubFor(WireMock.get(WireMock.urlPathEqualTo("/api/v1/users/1"))
                .willReturn(WireMock.okJson(USER_JSON)));
    }

    private String body(long itemId, int quantity) throws Exception {
        return objectMapper.writeValueAsString(
                new OrderRequest("ivan@example.com", List.of(new OrderItemRequest(itemId, quantity))));
    }

    @Test
    @DisplayName("POST /orders: persists order + items and returns user block")
    void createOrder_shouldPersistAndReturnUser() throws Exception {
        long itemId = seedItem();
        stubUserByEmail();

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(body(itemId, 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalPrice").value(1999.98))
                .andExpect(jsonPath("$.user.email").value("ivan@example.com"))
                .andExpect(jsonPath("$.items.length()").value(1));

        assertThat(orderRepository.count()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("select count(*) from order_items", Long.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("POST /orders: user service 404 -> our 404, nothing persisted")
    void createOrder_whenUserMissing_shouldReturn404() throws Exception {
        long itemId = seedItem();
        WIRE.stubFor(WireMock.get(WireMock.urlPathEqualTo("/api/v1/users/by-email"))
                .willReturn(WireMock.aResponse().withStatus(404)));

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(body(itemId, 1)))
                .andExpect(status().isNotFound());

        assertThat(orderRepository.count()).isZero();
    }

    @Test
    @DisplayName("POST /orders: connection reset -> fallback -> 503")
    void createOrder_whenConnectionReset_shouldReturn503() throws Exception {
        long itemId = seedItem();
        WIRE.stubFor(WireMock.get(WireMock.urlPathEqualTo("/api/v1/users/by-email"))
                .willReturn(WireMock.aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(body(itemId, 1)))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    @DisplayName("circuit breaker opens after 5 failures")
    void circuitBreaker_shouldOpenAfterThreshold() throws Exception {
        long itemId = seedItem();
        WIRE.stubFor(WireMock.get(WireMock.urlPathEqualTo("/api/v1/users/by-email"))
                .willReturn(WireMock.aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/orders")
                            .contentType("application/json")
                            .content(body(itemId, 1)))
                    .andExpect(status().isServiceUnavailable());
        }

        assertThat(circuitBreakerRegistry.circuitBreaker("userService").getState())
                .isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    @DisplayName("GET + DELETE: soft delete hides order but keeps the row")
    void getAndSoftDelete_shouldHideOrderButKeepRow() throws Exception {
        long itemId = seedItem();
        stubUserByEmail();
        stubUserById();

        String created = mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(body(itemId, 1)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        long orderId = objectMapper.readTree(created).get("id").asLong();

        mockMvc.perform(get("/api/v1/orders/" + orderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value("ivan@example.com"));

        mockMvc.perform(delete("/api/v1/orders/" + orderId))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/orders/" + orderId))
                .andExpect(status().isNotFound());

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from orders where id = ?", Long.class, orderId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("POST /orders: empty items -> 400 with field message")
    void createOrder_whenEmptyItems_shouldReturn400() throws Exception {
        String json = objectMapper.writeValueAsString(
                new OrderRequest("ivan@example.com", List.of()));

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("items")));
    }

    @Test
    @DisplayName("GET /orders: pagination + status filter on real DB")
    void getAll_shouldFilterByStatus() throws Exception {
        long itemId = seedItem();
        stubUserByEmail();
        stubUserById();

        mockMvc.perform(post("/api/v1/orders")
                        .contentType("application/json")
                        .content(body(itemId, 1)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/orders")
                        .param("status", "PENDING")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.totalElements").value(1));

        mockMvc.perform(get("/api/v1/orders").param("status", "PAID"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));
    }
}