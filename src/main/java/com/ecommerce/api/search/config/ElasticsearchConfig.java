package com.ecommerce.api.search.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.elasticsearch.repository.config.EnableElasticsearchRepositories;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@Configuration
@EnableJpaRepositories(basePackages = "com.ecommerce.api.repository")
@EnableElasticsearchRepositories(basePackages = "com.ecommerce.api.search.repository")
public class ElasticsearchConfig {
}