/**
 * Discovery queries: starting points for a subject, prerequisites, what to read next and the chapters of a concept.
 */
@ApplicationModule(displayName = "Discovery", allowedDependencies = {"shared", "catalog", "organization", "processing", "knowledge", "retrieval", "model", "conversation"})
package com.personallibrary.discovery;

import org.springframework.modulith.ApplicationModule;
