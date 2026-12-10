package com.kuleshov.orderservice.service;

import com.kuleshov.orderservice.client.UserClient;
import com.kuleshov.orderservice.dto.OrderItemRequest;
import com.kuleshov.orderservice.dto.OrderRequest;
import com.kuleshov.orderservice.dto.OrderResponse;
import com.kuleshov.orderservice.dto.OrderUpdateRequest;
import com.kuleshov.orderservice.dto.UserInfoDto;
import com.kuleshov.orderservice.entity.Item;
import com.kuleshov.orderservice.entity.Order;
import com.kuleshov.orderservice.entity.OrderItem;
import com.kuleshov.orderservice.entity.OrderStatus;
import com.kuleshov.orderservice.exception.InvalidOrderException;
import com.kuleshov.orderservice.exception.NotFoundException;
import com.kuleshov.orderservice.exception.ServiceUnavailableException;
import com.kuleshov.orderservice.mapper.OrderMapper;
import com.kuleshov.orderservice.repository.ItemRepository;
import com.kuleshov.orderservice.repository.OrderRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OrderService business rules")
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ItemRepository itemRepository;

    @Mock
    private UserClient userClient;

    @Spy
    private OrderMapper orderMapper = Mappers.getMapper(OrderMapper.class);

    @InjectMocks
    private OrderService orderService;

    private UserInfoDto user() {
        return new UserInfoDto(1L, "ivan@example.com", "Ivan", "Petrov");
    }

    private Item item(long id, String price) {
        Item item = new Item("Item-" + id, new BigDecimal(price));
        item.setId(id);
        return item;
    }

    @Test
    @DisplayName("create: resolves user by email and computes total server-side")
    void createOrder_shouldComputeTotalAndAttachUser() {
        when(userClient.findByEmail("ivan@example.com")).thenReturn(Optional.of(user()));
        when(itemRepository.findById(1L)).thenReturn(Optional.of(item(1L, "999.99")));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(10L);
            return order;
        });

        OrderRequest request = new OrderRequest("ivan@example.com",
                List.of(new OrderItemRequest(1L, 2)));

        OrderResponse response = orderService.createOrder(request);

        assertThat(response.id()).isEqualTo(10L);
        assertThat(response.totalPrice()).isEqualByComparingTo("1999.98");
        assertThat(response.user().email()).isEqualTo("ivan@example.com");
        assertThat(response.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(response.items()).hasSize(1);
    }

    @Test
    @DisplayName("create: user service unavailable -> nothing saved")
    void createOrder_whenUserUnavailable_shouldThrowAndNotSave() {
        when(userClient.findByEmail("ivan@example.com")).thenReturn(Optional.empty());

        OrderRequest request = new OrderRequest("ivan@example.com",
                List.of(new OrderItemRequest(1L, 1)));

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(ServiceUnavailableException.class);

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    @DisplayName("create: unknown item -> not found")
    void createOrder_whenItemMissing_shouldThrowNotFound() {
        when(userClient.findByEmail("ivan@example.com")).thenReturn(Optional.of(user()));
        when(itemRepository.findById(99L)).thenReturn(Optional.empty());

        OrderRequest request = new OrderRequest("ivan@example.com",
                List.of(new OrderItemRequest(99L, 1)));

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("create: non-positive quantity rejected")
    void createOrder_whenQuantityZero_shouldThrowInvalid() {
        when(userClient.findByEmail("ivan@example.com")).thenReturn(Optional.of(user()));

        OrderRequest request = new OrderRequest("ivan@example.com",
                List.of(new OrderItemRequest(1L, 0)));

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(InvalidOrderException.class);
    }

    @Test
    @DisplayName("get: missing order -> not found")
    void getOrder_whenMissing_shouldThrowNotFound() {
        when(orderRepository.findById(5L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getOrderResponse(5L))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("update: replaces items and recalculates total")
    void updateOrder_shouldRecalculateTotal() {
        Item laptop = item(1L, "999.99");

        Order existing = new Order();
        existing.setId(10L);
        existing.setUserId(1L);
        existing.setStatus(OrderStatus.PENDING);
        existing.addItem(new OrderItem(laptop, 2));
        existing.setTotalPrice(new BigDecimal("1999.98"));

        when(orderRepository.findById(10L)).thenReturn(Optional.of(existing));
        when(itemRepository.findById(1L)).thenReturn(Optional.of(laptop));
        when(userClient.findById(1L)).thenReturn(Optional.of(user()));

        OrderUpdateRequest request = new OrderUpdateRequest(OrderStatus.PAID,
                List.of(new OrderItemRequest(1L, 1)));

        OrderResponse response = orderService.updateOrder(10L, request);

        assertThat(response.totalPrice()).isEqualByComparingTo("999.99");
        assertThat(response.status()).isEqualTo(OrderStatus.PAID);
        assertThat(response.items()).hasSize(1);
    }

    @Test
    @DisplayName("delete: soft delete flips flag, never physically deletes")
    void deleteOrder_shouldFlipDeletedFlag() {
        Order existing = new Order();
        existing.setId(10L);
        when(orderRepository.findById(10L)).thenReturn(Optional.of(existing));

        orderService.deleteOrder(10L);

        assertThat(existing.isDeleted()).isTrue();
        verify(orderRepository, never()).delete(any(Order.class));
        verify(orderRepository, never()).deleteById(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("list: delegates specification and enriches with user")
    void getAllResponses_shouldReturnPageWithUser() {
        Order order = new Order();
        order.setId(10L);
        order.setUserId(1L);
        order.setStatus(OrderStatus.PENDING);
        Pageable pageable = PageRequest.of(0, 10);

        when(orderRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(order), pageable, 1));
        when(userClient.findById(1L)).thenReturn(Optional.of(user()));

        Page<OrderResponse> page = orderService.getAllResponses(null, null, null, pageable);

        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).user().email()).isEqualTo("ivan@example.com");
    }
}