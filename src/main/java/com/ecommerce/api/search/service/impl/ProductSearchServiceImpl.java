package com.ecommerce.api.search.service.impl;

import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.json.JsonData;
import com.ecommerce.api.dto.response.ProductResponse;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.search.document.ProductDocument;
import com.ecommerce.api.search.repository.ProductSearchRepository;
import com.ecommerce.api.search.service.ProductSearchService;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProductSearchServiceImpl implements ProductSearchService {

    private final ProductSearchRepository productSearchRepository;
    private final ProductRepository productRepository;
    private final ElasticsearchOperations elasticsearchOperations;

    @Override
    @Retry(name = "elasticsearchSync")
    @CircuitBreaker(name = "elasticsearchSync", fallbackMethod = "indexProductFallback")
    public void indexProduct(Product product) {
        ProductDocument document = mapToDocument(product);
        productSearchRepository.save(document);
        log.info("Ürün Elasticsearch'e indekslendi. productId={}", product.getId());
    }

    public void indexProductFallback(Product product, Throwable throwable) {
        log.warn("[RESILIENCE4J FALLBACK] Ürün Elasticsearch'e indekslenemedi (ana PostgreSQL işlemi korundu). productId={}, sebep={}",
                product.getId(), throwable.getMessage());
    }

    @Override
    @Retry(name = "elasticsearchSync")
    @CircuitBreaker(name = "elasticsearchSync", fallbackMethod = "deleteProductFromIndexFallback")
    public void deleteProductFromIndex(Long productId) {
        productSearchRepository.deleteById(String.valueOf(productId));
        log.info("Ürün Elasticsearch indeksinden silindi. productId={}", productId);
    }

    public void deleteProductFromIndexFallback(Long productId, Throwable throwable) {
        log.warn("[RESILIENCE4J FALLBACK] Ürün Elasticsearch indeksinden silinemedi. productId={}, sebep={}",
                productId, throwable.getMessage());
    }

    @Override
    @Transactional(readOnly = true)
    public long reindexAllProducts() {
        List<ProductDocument> documents = productRepository.findAll()
                .stream()
                .map(this::mapToDocument)
                .toList();

        productSearchRepository.deleteAll();
        if (!documents.isEmpty()) {
            productSearchRepository.saveAll(documents);
        }
        log.info("Toplu Elasticsearch reindex tamamlandı. Toplam ürün: {}", documents.size());
        return documents.size();
    }

    @Override
    @CircuitBreaker(name = "elasticsearchSearch", fallbackMethod = "searchProductsFallback")
    public Page<ProductResponse> searchProducts(
            String keyword,
            Long categoryId,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            Boolean inStockOnly,
            Pageable pageable
    ) {
        BoolQuery.Builder boolQuery = new BoolQuery.Builder();

        if (StringUtils.hasText(keyword)) {
            boolQuery.must(m -> m.multiMatch(mm -> mm
                    .query(keyword)
                    .fields("name^3", "categoryName^2", "description", "sku")
                    .fuzziness("AUTO")
            ));
        } else {
            boolQuery.must(m -> m.matchAll(ma -> ma));
        }

        if (categoryId != null) {
            boolQuery.filter(f -> f.term(t -> t
                    .field("categoryId")
                    .value(categoryId)
            ));
        }

        if (minPrice != null || maxPrice != null) {
            boolQuery.filter(f -> f.range(r -> {
                r.field("price");
                if (minPrice != null) {
                    r.gte(JsonData.of(minPrice.doubleValue()));
                }
                if (maxPrice != null) {
                    r.lte(JsonData.of(maxPrice.doubleValue()));
                }
                return r;
            }));
        }

        if (Boolean.TRUE.equals(inStockOnly)) {
            boolQuery.filter(f -> f.range(r -> r
                    .field("stockQuantity")
                    .gt(JsonData.of(0))
            ));
        }

        Query query = Query.of(q -> q.bool(boolQuery.build()));

        NativeQuery nativeQuery = NativeQuery.builder()
                .withQuery(query)
                .withPageable(pageable)
                .build();

        SearchHits<ProductDocument> searchHits = elasticsearchOperations.search(nativeQuery, ProductDocument.class);

        List<ProductResponse> content = searchHits.getSearchHits()
                .stream()
                .map(SearchHit::getContent)
                .map(this::mapToResponse)
                .toList();

        return new PageImpl<>(content, pageable, searchHits.getTotalHits());
    }

    @Transactional(readOnly = true)
    public Page<ProductResponse> searchProductsFallback(
            String keyword,
            Long categoryId,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            Boolean inStockOnly,
            Pageable pageable,
            Throwable throwable
    ) {
        log.warn("[RESILIENCE4J FALLBACK] Elasticsearch arama devre dışı, PostgreSQL fallback devreye girdi. sebep={}",
                throwable.getMessage());

        return productRepository.searchFallback(
                keyword,
                categoryId,
                minPrice,
                maxPrice,
                Boolean.TRUE.equals(inStockOnly),
                pageable
        ).map(this::mapEntityToResponse);
    }

    private ProductDocument mapToDocument(Product product) {
        return ProductDocument.builder()
                .id(String.valueOf(product.getId()))
                .name(product.getName())
                .description(product.getDescription())
                .price(product.getPrice().doubleValue())
                .stockQuantity(product.getStockQuantity())
                .sku(product.getSku())
                .categoryId(product.getCategory().getId())
                .categoryName(product.getCategory().getName())
                .build();
    }

    private ProductResponse mapToResponse(ProductDocument doc) {
        return ProductResponse.builder()
                .id(Long.valueOf(doc.getId()))
                .name(doc.getName())
                .description(doc.getDescription())
                .price(doc.getPrice() != null ? BigDecimal.valueOf(doc.getPrice()) : null)
                .stockQuantity(doc.getStockQuantity())
                .sku(doc.getSku())
                .categoryId(doc.getCategoryId())
                .categoryName(doc.getCategoryName())
                .build();
    }

    private ProductResponse mapEntityToResponse(Product product) {
        return ProductResponse.builder()
                .id(product.getId())
                .name(product.getName())
                .description(product.getDescription())
                .price(product.getPrice())
                .stockQuantity(product.getStockQuantity())
                .sku(product.getSku())
                .categoryId(product.getCategory().getId())
                .categoryName(product.getCategory().getName())
                .createdAt(product.getCreatedAt())
                .updatedAt(product.getUpdatedAt())
                .build();
    }
}