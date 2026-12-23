package com.ecommerce.api.controller;

import com.ecommerce.api.config.JwtAuthenticationFilter;
import com.ecommerce.api.config.JwtService;
import com.ecommerce.api.config.SecurityConfig;
import com.ecommerce.api.dto.request.AuthenticationRequest;
import com.ecommerce.api.service.AuthenticationService;
import com.ecommerce.api.service.ProductSearchService;
import com.ecommerce.api.service.ProductService;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.security.SignatureException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({AuthenticationController.class, ProductController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
class HttpSecurityErrorHandlingTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthenticationService authenticationService;

    @MockitoBean
    private ProductService productService;

    @MockitoBean
    private ProductSearchService productSearchService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private UserDetailsService userDetailsService;

    @MockitoBean
    private AuthenticationProvider authenticationProvider;

    @Test
    @DisplayName("POST /api/v1/auth/authenticate - Yanlış şifre ile login 401 dönmeli")
    void login_WithWrongPassword_ShouldReturn401() throws Exception {
        when(authenticationService.authenticate(any(AuthenticationRequest.class)))
                .thenThrow(new BadCredentialsException("Bad credentials"));

        mockMvc.perform(post("/api/v1/auth/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"user@example.com","password":"wrong-password"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    @DisplayName("POST /api/v1/auth/authenticate - Bozuk JSON gövdesi 400 dönmeli")
    void login_WithMalformedJson_ShouldReturn400() throws Exception {
        mockMvc.perform(post("/api/v1/auth/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{ bozuk json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    @DisplayName("GET /api/v1/products - Süresi dolmuş token ile herkese açık endpoint 200 dönmeli")
    void getProducts_WithExpiredToken_ShouldReturn200() throws Exception {
        when(jwtService.extractUsername("expired-token"))
                .thenThrow(new ExpiredJwtException(null, null, "JWT expired"));
        when(productService.getAllProducts()).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/products")
                        .header("Authorization", "Bearer expired-token"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("POST /api/v1/products - Bozuk imzalı token ile korumalı endpoint 401 dönmeli")
    void createProduct_WithInvalidSignatureToken_ShouldReturn401() throws Exception {
        when(jwtService.extractUsername("tampered-token"))
                .thenThrow(new SignatureException("Invalid signature"));

        mockMvc.perform(post("/api/v1/products")
                        .header("Authorization", "Bearer tampered-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Test","price":100,"stockQuantity":5,"sku":"SKU-1","categoryId":1}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }
}