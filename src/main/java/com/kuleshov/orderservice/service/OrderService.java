package com.kuleshov.orderservice.service;

import com.kuleshov.orderservice.entity.Order;
import com.kuleshov.orderservice.entity.OrderStatus;
import com.kuleshov.orderservice.exception.InvalidOrderException;
import com.kuleshov.orderservice.exception.NotFoundException;
import com.kuleshov.orderservice.repository.OrderRepository;
import com.kuleshov.orderservice.specification.OrderSpecification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;

    public OrderService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional
    public Order createOrder(Long userId, Order order) {
        if (order.getItems().isEmpty()) {
            throw new InvalidOrderException("Order must contain at least one item");
        }
        order.getItems().forEach(item -> {
            if (item.getQuantity() <= 0) {
                throw new InvalidOrderException("Item quantity must be positive");
            }
        });

        order.setUserId(userId);
        order.setStatus(OrderStatus.PENDING);
        order.setDeleted(false);
        recalculateTotal(order);

        Order saved = orderRepository.save(order);
        log.info("Created order id={} for user id={} with {} items",
                saved.getId(), userId, saved.getItems().size());
        return saved;
    }

    @Transactional(readOnly = true)
    public Order getById(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Order not found with id: " + id));
    }

    @Transactional(readOnly = true)
    public Page<Order> getAll(OrderStatus status, LocalDateTime createdFrom,
                              LocalDateTime createdTo, Pageable pageable) {
        Specification<Order> spec = OrderSpecification.buildFilter(status, createdFrom, createdTo);
        return orderRepository.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public Page<Order> getByUserId(Long userId, Pageable pageable) {
        return orderRepository.findAll(OrderSpecification.userIdEquals(userId), pageable);
    }

    @Transactional
    public Order updateOrder(Long id, Order incoming) {
        Order existing = getById(id);

        existing.setStatus(incoming.getStatus());
        existing.clearItems();
        incoming.getItems().forEach(existing::addItem);
        recalculateTotal(existing);

        log.info("Updated order id={}", id);
        return existing;
    }

    @Transactional
    public void deleteOrder(Long id) {
        Order order = getById(id);
        order.setDeleted(true);
        log.info("Soft deleted order id={}", id);
    }

    private void recalculateTotal(Order order) {
        BigDecimal total = order.getItems().stream()
                .map(oi -> oi.getItem().getPrice()
                        .multiply(BigDecimal.valueOf(oi.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        order.setTotalPrice(total);
    }
}