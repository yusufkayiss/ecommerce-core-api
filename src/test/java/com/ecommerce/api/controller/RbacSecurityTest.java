package com.ecommerce.api.controller;

import com.ecommerce.api.config.JwtAuthenticationFilter;
import com.ecommerce.api.config.JwtService;
import com.ecommerce.api.config.SecurityConfig;
import com.ecommerce.api.dto.request.CreateProductRequest;
import com.ecommerce.api.dto.response.ProductResponse;
import com.ecommerce.api.service.ProductSearchService;
import com.ecommerce.api.service.ProductService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ProductController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
class RbacSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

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

    private CreateProductRequest sampleRequest() {
        return CreateProductRequest.builder()
                .name("Mekanik Klavye")
                .description("RGB Switch")
                .price(new BigDecimal("3500.00"))
                .stockQuantity(15)
                .sku("KEY-999")
                .categoryId(1L)
                .build();
    }

    @Test
    @DisplayName("GET /api/v1/products - Anonim kullanıcılar ürünleri listeleyebilmeli (200 OK)")
    void publicGetProducts_ShouldAllowAnonymous() throws Exception {
        when(productService.getAllProducts()).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/products"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("POST /api/v1/products - Token olmadan istek atılırsa 401 Unauthorized JSON dönmeli")
    void createProduct_WithoutAuth_ShouldReturn401() throws Exception {
        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(sampleRequest())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    @WithMockUser(roles = "CUSTOMER")
    @DisplayName("POST /api/v1/products - CUSTOMER rolü ürün eklemeye çalışırsa 403 Forbidden dönmeli")
    void createProduct_AsCustomer_ShouldReturn403() throws Exception {
        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(sampleRequest())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("POST /api/v1/products - ADMIN rolü ürün ekleyebilmeli (201 Created)")
    void createProduct_AsAdmin_ShouldReturn201() throws Exception {
        ProductResponse response = ProductResponse.builder()
                .id(10L)
                .name("Mekanik Klavye")
                .sku("KEY-999")
                .build();

        when(productService.createProduct(any(CreateProductRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(sampleRequest())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(10))
                .andExpect(jsonPath("$.sku").value("KEY-999"));
    }
}