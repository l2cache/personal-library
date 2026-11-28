/**
 * Stage pipeline: text, sections, chunks and embeddings.
 */
@ApplicationModule(displayName = "Processing", allowedDependencies = {"shared", "storage", "model", "catalog"})
package com.personallibrary.processing;

import org.springframework.modulith.ApplicationModule;