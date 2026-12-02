# Modules

The service is a Spring Modulith modular monolith. Every direct sub-package of `com.personallibrary` is an application
module.

## Code locations

- `src/main/java/com/personallibrary/<module>/package-info.java` - declares the module and its allowed dependencies
  (`@ApplicationModule(allowedDependencies = ...)`).
- `src/test/java/com/personallibrary/ModularityTest.java` - runs `ApplicationModules.verify()`.
- `shared/` - `UuidV7`, `BookId`, `ApiException`, `ProblemExceptionHandler`, `JdbcConfiguration` (auditing), `PdfText` (strings out of a PDF) and `SafeText` (cutting text without splitting a surrogate pair; cleaning text for a vendor - the one place to shorten text that goes to a model or the database).
- `storage/` - `PdfBlobStore`, `CacheDirectory`, `PdfLocalCopy` (see the storage topics).
- `catalog/` - `UploadService`, `EligibilityPolicy`, `BookService`, `Book`/`Author`, `CatalogSearch`/`CatalogCriteria`, `PdfExtractor`, `BookIdentifier`, the events `BookCatalogued`, `BookStored` and `BookCardRefreshed`, `internal/` repositories, `web/BookController` (see the catalog topics).
- `organization/` - `Tag`, `BookTags`/`BookTagging`, `Category`/`CategoryTree`/`CategoryService`, `ReadingState`, `BookCollection`/`CollectionService`/`CollectionMembership`, `CardFacetProjector`, `internal/` repositories, `web/` controllers (see the organization topics).
- `processing/` - the stage API (`Stage`, `StageKey`, `ProcessingService`) in the root package; `internal/` holds the job engine and the local stages, `web/` the processing endpoints (see the processing topics). It reads catalog data only through the public `BookService`, `IndexingProgress`, `CoverService` and `PageLabelService`; the catalog reaches it only through the `BookCatalogued` event and the `PageLabelProvider` port it implements.
- `model/` - public gateways, resolver, prompt repository, call types and the read ports `LlmCallQueries` and `ModelStatus` in the root package; `internal/` (all package-private) holds the vendors, gateways, `LlmCallLog`, `VendorRegistry` and prompt loading (see the model topics).
- `system/` - `SystemInfoService` and `web/SystemInfoController` (`GET /api/system/info`), plus the controllers that show the model layer: `ModelsController`, `PromptsController`, `LlmCallsController`. They use only the public ports of `model`. `UserSettingsService` and `web/UserSettingsController` (`GET/PUT /api/settings`, table `user_settings`) hold the owner's settings (the explanation language); `conversation` reads them.

## Modules and allowed dependencies

| Module | Responsibility | May depend on |
|---|---|---|
| `shared` | ids, error model (open module, usable by all) | - |
| `storage` | PDF large objects, disposable cache | shared |
| `model` | vendors, prompts, LLM gateway, call log | shared |
| `catalog` | books, authors, upload, catalog read model | shared, storage, model |
| `organization` | tags, categories, reading state, collections | shared, catalog |
| `processing` | stage pipeline, text, sections, chunks, embeddings | shared, storage, model, catalog |
| `knowledge` | classification, summaries, concept graph, overlap | shared, processing, model, organization |
| `retrieval` | scope resolution, hybrid search, passage retrieval | shared, catalog, processing, organization, model |
| `conversation` | conversations, message tree, grounded answers, citations ([conversation/model.md](../conversation/model.md)) | shared, catalog, processing, retrieval, model, knowledge, system |
| `discovery` | discovery queries (starting points, connections) | shared, catalog, organization, processing, knowledge, retrieval, model, conversation |
| `system` | application information, settings | shared, model |

Modules without classes beyond `package-info.java` are declared so that the dependency rules apply from the first
class written. `shared`, `storage`, `catalog`, `organization`, `model`, `processing` and `system` have code; `catalog` calls only the root package of `storage`. `model` depends only on `shared` and exposes read ports (query interfaces with record results) for the pages that browse its data, so nothing in `model.internal` has to be public.

## Rules

- A module MUST only use the root package of another module (its public API). Sub-packages (`internal`, ...) are
  private. Reason: `ApplicationModules.verify()` fails otherwise.
- REST controllers live in `<module>.web` and are part of the module, not of its API.
- A dependency not listed in the table MUST be added to the module's `package-info.java` and to this table together.
  Reason: the table and the verification must not diverge.
- Cross-module reactions MUST use Modulith application events instead of direct calls when the dependency would point
  against the table.

## Shared building blocks

- **Ids**: `UuidV7.generate()` creates time-ordered UUIDs; typed ids such as `BookId` wrap a `UUID`.
- **Errors**: every error response is `application/problem+json` with a `code` property. Throw `ApiException(status,
  code, message)` for domain errors; framework errors (404, 400, ...) get the HTTP status name as `code`; anything
  unexpected becomes `500` with code `INTERNAL_SERVER_ERROR` and the detail is only logged. `ApiException` can carry
  extra problem properties (for example `existingBookId`), which are written into the problem body.

## OpenAPI

springdoc serves `/v3/api-docs` and Swagger UI at `/swagger-ui.html`. Controllers SHOULD declare `produces =
MediaType.APPLICATION_JSON_VALUE` so the generated client types are precise.

**Requiredness convention.** `shared/OpenApiConfig` marks every property of every schema as `required`; a DTO field
that may be absent or null MUST be annotated `@Schema(nullable = true)`. Reason: springdoc lists no required
properties on its own, which makes every generated TypeScript field optional. The UI therefore treats non-nullable
fields as always present.