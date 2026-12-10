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
import com.kuleshov.orderservice.specification.OrderSpecification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final ItemRepository itemRepository;
    private final UserClient userClient;
    private final OrderMapper orderMapper;

    public OrderService(OrderRepository orderRepository,
                        ItemRepository itemRepository,
                        UserClient userClient,
                        OrderMapper orderMapper) {
        this.orderRepository = orderRepository;
        this.itemRepository = itemRepository;
        this.userClient = userClient;
        this.orderMapper = orderMapper;
    }

    @Transactional
    public OrderResponse createOrder(OrderRequest request) {
        UserInfoDto user = userClient.findByEmail(request.userEmail())
                .orElseThrow(() -> new ServiceUnavailableException(
                        "User Service unavailable, cannot resolve user by email"));

        Order order = orderMapper.toEntity(request);
        request.items().forEach(itemRequest -> addItem(order, itemRequest));

        order.setUserId(user.id());
        order.setStatus(OrderStatus.PENDING);
        order.setDeleted(false);
        recalculateTotal(order);

        Order saved = orderRepository.save(order);
        log.info("Created order id={} for user id={}", saved.getId(), saved.getUserId());
        return orderMapper.toResponse(saved, user);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderResponse(Long id) {
        return toResponseWithUser(getById(id));
    }

    @Transactional(readOnly = true)
    public Page<OrderResponse> getAllResponses(OrderStatus status, LocalDateTime createdFrom,
                                               LocalDateTime createdTo, Pageable pageable) {
        return orderRepository
                .findAll(OrderSpecification.buildFilter(status, createdFrom, createdTo), pageable)
                .map(this::toResponseWithUser);
    }

    @Transactional(readOnly = true)
    public Page<OrderResponse> getByUserResponses(Long userId, Pageable pageable) {
        return orderRepository
                .findAll(OrderSpecification.userIdEquals(userId), pageable)
                .map(this::toResponseWithUser);
    }

    @Transactional
    public OrderResponse updateOrder(Long id, OrderUpdateRequest request) {
        Order existing = getById(id);

        existing.setStatus(request.status());
        existing.clearItems();
        request.items().forEach(itemRequest -> addItem(existing, itemRequest));
        recalculateTotal(existing);

        log.info("Updated order id={}", id);
        return toResponseWithUser(existing);
    }

    @Transactional
    public void deleteOrder(Long id) {
        Order order = getById(id);
        order.setDeleted(true);
        log.info("Soft deleted order id={}", id);
    }

    private Order getById(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Order not found with id: " + id));
    }

    private void addItem(Order order, OrderItemRequest itemRequest) {
        if (itemRequest.quantity() <= 0) {
            throw new InvalidOrderException("Item quantity must be positive");
        }
        Item item = itemRepository.findById(itemRequest.itemId())
                .orElseThrow(() -> new NotFoundException("Item not found with id: " + itemRequest.itemId()));

        OrderItem orderItem = orderMapper.toItemEntity(itemRequest);
        orderItem.setItem(item);
        order.addItem(orderItem);
    }

    private OrderResponse toResponseWithUser(Order order) {
        UserInfoDto user = userClient.findById(order.getUserId()).orElse(null);
        return orderMapper.toResponse(order, user);
    }

    private void recalculateTotal(Order order) {
        BigDecimal total = order.getItems().stream()
                .map(oi -> oi.getItem().getPrice()
                        .multiply(BigDecimal.valueOf(oi.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        order.setTotalPrice(total);
    }
}