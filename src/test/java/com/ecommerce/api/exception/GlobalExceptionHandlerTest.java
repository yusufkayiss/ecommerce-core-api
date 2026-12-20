package com.ecommerce.api.exception;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.MockMvc;
import org.junit.jupiter.api.DisplayName;

import com.ecommerce.api.dto.response.ErrorResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler handler;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        handler = new GlobalExceptionHandler();
        request = new MockHttpServletRequest("POST", "/api/v1/orders");
    }

    @Test
    void handleGlobalException_shouldNotLeakInternalMessage() {
        Exception ex = new RuntimeException("PSQLException: relation secret_table does not exist");

        ResponseEntity<ErrorResponse> response = handler.handleGlobalException(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getMessage()).isEqualTo("Beklenmeyen bir sunucu hatası oluştu.");
        assertThat(response.getBody().getMessage()).doesNotContain("secret_table");
        assertThat(response.getBody().getPath()).isEqualTo("/api/v1/orders");
    }

    @Test
    void handleValidationExceptions_shouldSupportBothFieldAndObjectErrors() throws NoSuchMethodException {
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "orderRequest");
        bindingResult.addError(new FieldError("orderRequest", "quantity", "pozitif olmalı"));
        bindingResult.addError(new ObjectError("orderRequest", "toplam tutar geçersiz"));

        Method dummy = this.getClass().getDeclaredMethod("handleValidationExceptions_shouldSupportBothFieldAndObjectErrors");
        MethodArgumentNotValidException ex = new MethodArgumentNotValidException(
                new MethodParameter(dummy, -1), bindingResult);

        ResponseEntity<ErrorResponse> response = handler.handleValidationExceptions(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getValidationErrors())
                .containsEntry("quantity", "pozitif olmalı")
                .containsEntry("orderRequest", "toplam tutar geçersiz");
    }

    @Test
    void handleDataIntegrityViolation_shouldReturnConflict() {
        DataIntegrityViolationException ex = new DataIntegrityViolationException("chk_stock_non_negative");

        ResponseEntity<ErrorResponse> response = handler.handleDataIntegrityViolation(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getMessage()).doesNotContain("chk_stock_non_negative");
    }

    @Test
    void handleAuthenticationException_shouldReturnUnauthorized() {
        ResponseEntity<ErrorResponse> response = handler.handleAuthenticationException(
                new BadCredentialsException("bad creds"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void handleAccessDeniedException_shouldReturnForbidden() {
        ResponseEntity<ErrorResponse> response = handler.handleAccessDeniedException(
                new AccessDeniedException("denied"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private MockMvc conflictMockMvc() {
        return MockMvcBuilders.standaloneSetup(new FailingTestController())
                .setControllerAdvice(handler)
                .build();
    }

    @Test
    @DisplayName("InsufficientStockException 409 Conflict ve ErrorResponse donmeli")
    void shouldReturn409ForInsufficientStock() throws Exception {
        conflictMockMvc().perform(get("/test/conflict/stock"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Stok yetersiz: Mouse"));
    }

    @Test
    @DisplayName("DuplicateResourceException 409 Conflict ve ErrorResponse donmeli")
    void shouldReturn409ForDuplicateResource() throws Exception {
        conflictMockMvc().perform(get("/test/conflict/duplicate"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("SKU zaten mevcut: SKU-1"));
    }

    @Test
    @DisplayName("IdempotencyConflictException 409 Conflict ve ErrorResponse donmeli")
    void shouldReturn409ForIdempotencyConflict() throws Exception {
        conflictMockMvc().perform(get("/test/conflict/idempotency"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Ayni istek isleniyor"));
    }

    @RestController
    static class FailingTestController {
        @GetMapping("/test/conflict/stock")
        void stock() {
            throw new InsufficientStockException("Stok yetersiz: Mouse");
        }

        @GetMapping("/test/conflict/duplicate")
        void duplicate() {
            throw new DuplicateResourceException("SKU zaten mevcut: SKU-1");
        }

        @GetMapping("/test/conflict/idempotency")
        void idempotency() {
            throw new IdempotencyConflictException("Ayni istek isleniyor");
        }
    }
}