-- Step 10: library organisation (reading state, categories) and catalog search (book_card search and facet columns).

CREATE TABLE reading_state (
    book_id        uuid PRIMARY KEY REFERENCES book (id) ON DELETE CASCADE,
    version        bigint      NOT NULL DEFAULT 0,
    favorite       boolean     NOT NULL DEFAULT false,
    reading_status text        NOT NULL DEFAULT 'UNREAD',
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT reading_state_status_check
        CHECK (reading_status IN ('UNREAD', 'WANT_TO_READ', 'READING', 'FINISHED', 'ABANDONED'))
);

-- Two-level subject taxonomy: a category (parent_id null) with optional subcategories.
CREATE TABLE category (
    id         uuid PRIMARY KEY,
    parent_id  uuid        REFERENCES category (id) ON DELETE CASCADE,
    name       text        NOT NULL,
    ordinal    integer     NOT NULL DEFAULT 0,
    version    bigint      NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT category_not_own_parent CHECK (parent_id IS NULL OR parent_id <> id)
);

-- Sibling names are unique ignoring case; top-level categories are siblings of each other.
CREATE UNIQUE INDEX category_sibling_name_idx
    ON category (coalesce(parent_id, '00000000-0000-0000-0000-000000000000'::uuid), lower(name));
CREATE INDEX category_parent_idx ON category (parent_id);

CREATE FUNCTION category_enforce_depth() RETURNS trigger AS $$
BEGIN
    IF NEW.parent_id IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM category p WHERE p.id = NEW.parent_id AND p.parent_id IS NOT NULL) THEN
            RAISE EXCEPTION 'categories have two levels: the parent of a category cannot itself have a parent'
                USING ERRCODE = 'check_violation';
        END IF;
        IF TG_OP = 'UPDATE' AND EXISTS (SELECT 1 FROM category ch WHERE ch.parent_id = NEW.id) THEN
            RAISE EXCEPTION 'categories have two levels: a category with subcategories cannot get a parent'
                USING ERRCODE = 'check_violation';
        END IF;
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

CREATE TRIGGER category_depth BEFORE INSERT OR UPDATE OF parent_id ON category
    FOR EACH ROW EXECUTE FUNCTION category_enforce_depth();

CREATE TABLE book_category (
    book_id     uuid             NOT NULL REFERENCES book (id) ON DELETE CASCADE,
    category_id uuid             NOT NULL REFERENCES category (id) ON DELETE CASCADE,
    source      text             NOT NULL,
    confidence  double precision,
    -- a model assignment the owner removed stays as a rejection, so the model does not assign it again
    rejected_by_user boolean     NOT NULL DEFAULT false,
    llm_call_id uuid,
    PRIMARY KEY (book_id, category_id),
    CONSTRAINT book_category_source_check CHECK (source IN ('USER', 'MODEL'))
);

CREATE INDEX book_category_category_idx ON book_category (category_id);

CREATE INDEX tag_name_trgm_idx ON tag USING gin (normalized_name gin_trgm_ops);

-- The terms of a text that contain a symbol (C++, C#, F#, .NET, AT&T): lower case, unaccented, without surrounding
-- punctuation. Full-text and trigram indexes ignore symbols, so the catalog search matches these terms exactly, through
-- a GIN index on the array. The search text is split the same way in CatalogCriteriaSql.parse.
CREATE FUNCTION book_card_symbol_terms(p_text text) RETURNS text[]
    LANGUAGE sql STABLE AS $$
    SELECT coalesce(array_agg(DISTINCT x.t), ARRAY[]::text[])
    FROM regexp_split_to_table(lower(unaccent(p_text)), '\s+') AS t0,
    LATERAL (SELECT regexp_replace(regexp_replace(t0, '[,;:!?)\]}"'']+$', ''), '^[(\[{"'']+', '') AS t) x
    WHERE x.t ~ '[[:alnum:]]' AND (x.t ~ '[+#@&]' OR x.t ~ '^\.[^.]')
$$;

-- book_card: search columns (written by the catalog's BookCardProjector) and facets (written by the organization
-- module through BookCardFacets). title_search/authors_search are lower case and unaccented.
ALTER TABLE book_card
    ADD COLUMN subtitle        text,
    ADD COLUMN author_ids      uuid[]   NOT NULL DEFAULT ARRAY[]::uuid[],
    ADD COLUMN language        text,
    ADD COLUMN published_year  integer,
    ADD COLUMN favorite        boolean  NOT NULL DEFAULT false,
    ADD COLUMN reading_status  text     NOT NULL DEFAULT 'UNREAD',
    ADD COLUMN tag_ids         uuid[]   NOT NULL DEFAULT ARRAY[]::uuid[],
    ADD COLUMN category_ids    uuid[]   NOT NULL DEFAULT ARRAY[]::uuid[],
    ADD COLUMN title_search    text     NOT NULL DEFAULT '',
    ADD COLUMN authors_search  text     NOT NULL DEFAULT '',
    ADD COLUMN search_tsv      tsvector NOT NULL DEFAULT ''::tsvector,
    ADD COLUMN symbol_terms    text[]   NOT NULL DEFAULT ARRAY[]::text[];

-- Language tags are stored with "-" (BCP 47): pt_BR becomes pt-BR.
UPDATE book SET language = replace(language, '_', '-') WHERE language LIKE '%\_%';

UPDATE book_card c SET
    subtitle = b.subtitle,
    language = b.language,
    published_year = b.published_year,
    author_ids = au.ids,
    authors = au.names,
    tag_ids = coalesce((SELECT array_agg(DISTINCT bt.tag_id) FROM book_tag bt
                        WHERE bt.book_id = b.id AND NOT bt.rejected_by_user), ARRAY[]::uuid[]),
    symbol_terms = book_card_symbol_terms(b.title || ' ' || coalesce(b.subtitle, '') || ' '
                                          || array_to_string(au.names, ' ')),
    title_search = lower(unaccent(b.title)),
    authors_search = lower(unaccent(array_to_string(au.names, ' '))),
    search_tsv = setweight(to_tsvector('simple', unaccent(b.title)), 'A')
        || setweight(to_tsvector('simple', unaccent(array_to_string(au.names, ' '))), 'B')
        || setweight(to_tsvector('simple', unaccent(coalesce(b.subtitle, ''))), 'C')
FROM book b
CROSS JOIN LATERAL (
    SELECT coalesce(array_agg(a.display_name ORDER BY ba.ordinal), ARRAY[]::text[]) AS names,
           coalesce(array_agg(a.id ORDER BY ba.ordinal), ARRAY[]::uuid[]) AS ids
    FROM book_author ba JOIN author a ON a.id = ba.author_id
    WHERE ba.book_id = b.id) au
WHERE b.id = c.book_id;

ALTER TABLE book_card
    ADD CONSTRAINT book_card_reading_status_check
        CHECK (reading_status IN ('UNREAD', 'WANT_TO_READ', 'READING', 'FINISHED', 'ABANDONED'));

CREATE INDEX book_card_symbol_terms_idx ON book_card USING gin (symbol_terms);
CREATE INDEX book_card_tsv_idx ON book_card USING gin (search_tsv);
CREATE INDEX book_card_title_trgm_idx ON book_card USING gin (title_search gin_trgm_ops);
CREATE INDEX book_card_authors_trgm_idx ON book_card USING gin (authors_search gin_trgm_ops);
CREATE INDEX book_card_author_ids_idx ON book_card USING gin (author_ids);
CREATE INDEX book_card_tag_ids_idx ON book_card USING gin (tag_ids);
CREATE INDEX book_card_category_ids_idx ON book_card USING gin (category_ids);
CREATE INDEX book_card_title_order_idx ON book_card (title_search, book_id);
CREATE INDEX book_card_favorite_idx ON book_card (created_at DESC, book_id DESC) WHERE favorite;
CREATE INDEX book_card_status_idx ON book_card (reading_status);
