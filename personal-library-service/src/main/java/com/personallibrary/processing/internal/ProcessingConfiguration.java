package com.personallibrary.processing.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({ProcessingProperties.class, IndexingProperties.class})
class ProcessingConfiguration {
}
