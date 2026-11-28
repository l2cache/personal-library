# Aggregates and persistence conventions

How aggregate roots are mapped with Spring Data JDBC. Every module that owns an aggregate follows this pattern;
the reference implementation is `catalog/Book` with `catalog/internal/BookRepository`.

## Code locations

- `shared/JdbcConfiguration` - enables Spring Data JDBC auditing and states the conventions in its Javadoc.
- `shared/UuidV7` - id generation.
- `catalog/Book`, `catalog/internal/BookRepository`, migrations `V3__book.sql` and `V4__book_version.sql`.

## Conventions

- An aggregate root is an immutable record. Its id is a `UUID id` component annotated `@Id`, assigned by the
  application with `UuidV7.generate()` in a static factory (`Book.create`). Typed ids such as `BookId` are for the
  API surface and are produced by a method on the record.
- A `Long version` component annotated `@Version` carries optimistic locking. It is `null` for a new aggregate, which
  makes Spring Data JDBC INSERT although the id is already set; loaded aggregates have the stored value. The table has
  `version bigint NOT NULL DEFAULT 0`. Reason: this is how Spring Data JDBC tells "new" from "existing" when ids are
  not database-generated.
- `@CreatedDate Instant createdAt` and `@LastModifiedDate Instant updatedAt` are filled by auditing; the columns are
  `timestamptz`. Application code MUST NOT set them.
- Saving returns the persisted instance (records are immutable): use the return value of `save`.
- Repositories are interfaces extending `ListCrudRepository<Root, UUID>` in the module `internal` package. Enum
  components are stored as their name in a `text` column.
- An embedded value object is a record component annotated `@Embedded.Nullable` (`Book.identification`, columns
  named after the record components); child rows are `@MappedCollection(idColumn = "book_id")` of records, a `List`
  with `keyColumn` for order (`Book.authors`) or a `Set`. Children are deleted and re-inserted on every
  save of the root.
- A component of a non-simple type stored as `jsonb` (`BookCollection.criteria`) needs reading and writing converters; `shared/JdbcConfiguration` is the only `AbstractJdbcConfiguration` and collects the converters of every bean of the type `shared/JdbcConverters` (`converters()` returns the list), so a module registers its own by declaring such a bean (`organization/CollectionJdbcConverters`) and never extends the configuration. Auditing stays enabled there.
- Read models, joins, full-text and vector queries use `JdbcClient` with hand-written SQL, not repositories.
- Another module refers to an aggregate by id only.

## How to add an aggregate

1. Add a Flyway migration with the table (columns in snake_case of the component names, `version bigint NOT NULL
   DEFAULT 0`, `created_at`, `updated_at`). Never edit an applied migration; add a new one.
2. Write the record with the annotations above and a `create` factory.
3. Add the repository interface and use it from a service in the module.
4. Cover the mapping with an integration test (insert, reload, version and audit columns).

## Pitfalls

- Passing a record with a non-null `version` to `save` is an UPDATE; a stale version fails with an optimistic locking
  exception.
- A unique-constraint violation on save surfaces as `DuplicateKeyException`; translate it where the meaning is known.
