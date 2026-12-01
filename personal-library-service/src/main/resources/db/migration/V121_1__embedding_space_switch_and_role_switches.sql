-- Step 21: switching the embedding space and the vendor of a role at runtime.
--
-- An embedding space has three states. ACTIVE: questions are answered from it and new text is embedded in it (exactly
-- one). BACKFILLING: the owner asked to switch to it; every book is embedded there too, retrieval stays on the ACTIVE
-- space until the last book is ready, then the two swap (at most one). INACTIVE: keeps its vectors, can be activated again
-- at no cost for what it already holds.
-- the status check was created unnamed: find it by what it checks instead of assuming its generated name
DO $$
DECLARE name text;
BEGIN
    FOR name IN SELECT conname FROM pg_constraint
                WHERE conrelid = 'embedding_space'::regclass AND contype = 'c'
                  AND pg_get_constraintdef(oid) LIKE '%INACTIVE%' LOOP
        EXECUTE format('ALTER TABLE embedding_space DROP CONSTRAINT %I', name);
    END LOOP;
END $$;
ALTER TABLE embedding_space ADD CONSTRAINT embedding_space_status_check
    CHECK (status IN ('ACTIVE', 'BACKFILLING', 'INACTIVE'));
CREATE UNIQUE INDEX embedding_space_one_backfilling_idx ON embedding_space (status) WHERE status = 'BACKFILLING';

-- When the backfill of the space began, when it ended in an activation (the last switch to it), and the reason of the
-- last failure to advance it (null while it advances), for the settings page.
ALTER TABLE embedding_space
    ADD COLUMN backfill_started_at timestamptz,
    ADD COLUMN activated_at        timestamptz,
    ADD COLUMN backfill_problem    text,
    ADD COLUMN fell_back_from      text;  -- on the ACTIVE space that replaced one whose model could not be called

-- The owner's runtime switch of a role's vendor and model; null: the configuration decides
-- (personal-library.models.roles.<role>, else the vendor each prompt or decision file requests).
ALTER TABLE user_settings
    ADD COLUMN generation_vendor      text,
    ADD COLUMN generation_model       text,
    ADD COLUMN classification_vendor  text,
    ADD COLUMN classification_model   text,
    ADD CONSTRAINT user_settings_generation_switch_check
        CHECK ((generation_vendor IS NULL) = (generation_model IS NULL)),
    ADD CONSTRAINT user_settings_classification_switch_check
        CHECK ((classification_vendor IS NULL) = (classification_model IS NULL));
