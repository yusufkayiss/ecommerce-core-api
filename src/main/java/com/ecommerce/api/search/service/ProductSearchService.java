package com.ecommerce.api.search.service;

import com.ecommerce.api.dto.response.ProductResponse;
import com.ecommerce.api.entity.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;

public interface ProductSearchService {

    void indexProduct(Product product);

    void deleteProductFromIndex(Long productId);

    long reindexAllProducts();

    Page<ProductResponse> searchProducts(
            String keyword,
            Long categoryId,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            Boolean inStockOnly,
            Pageable pageable
    );
}