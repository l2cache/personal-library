package com.personallibrary.retrieval.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({RerankProperties.class, PoolProperties.class})
class RetrievalConfiguration {
}
