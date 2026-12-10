package com.kuleshov.orderservice.client;

import com.kuleshov.orderservice.dto.UserInfoDto;
import com.kuleshov.orderservice.exception.UserNotFoundException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

@Component
public class UserClient {

    private static final Logger log = LoggerFactory.getLogger(UserClient.class);

    private final RestClient restClient;

    public UserClient(@Value("${USER_SERVICE_URL:http://localhost:8081}") String baseUrl) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    @CircuitBreaker(name = "userService", fallbackMethod = "findByEmailFallback")
    public Optional<UserInfoDto> findByEmail(String email) {
        return Optional.ofNullable(get("/api/v1/users/by-email?email={email}", email));
    }

    @CircuitBreaker(name = "userService", fallbackMethod = "findByIdFallback")
    public Optional<UserInfoDto> findById(Long userId) {
        return Optional.ofNullable(get("/api/v1/users/{id}", userId));
    }

    private UserInfoDto get(String uri, Object... vars) {
        var spec = restClient.get().uri(uri, vars);

        String auth = currentAuthHeader();
        if (auth != null) {
            spec = spec.header(HttpHeaders.AUTHORIZATION, auth);
        }

        return spec.retrieve()
                .onStatus(status -> status.value() == 404, (request, response) -> {
                    throw new UserNotFoundException("User not found in User Service");
                })
                .body(UserInfoDto.class);
    }

    private String currentAuthHeader() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        }
        return null;
    }

    private Optional<UserInfoDto> findByEmailFallback(String email, Throwable t) {
        if (t instanceof UserNotFoundException notFound) {
            throw notFound;
        }
        log.warn("Circuit breaker fallback (email={}): {}", email, t.getMessage());
        return Optional.empty();
    }

    private Optional<UserInfoDto> findByIdFallback(Long userId, Throwable t) {
        if (t instanceof UserNotFoundException notFound) {
            throw notFound;
        }
        log.warn("Circuit breaker fallback (userId={}): {}", userId, t.getMessage());
        return Optional.empty();
    }
}