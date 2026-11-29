-- A section kind for publisher and author boilerplate (copyright, credits, advertisements, about the author): chunked
-- like any text, but a search leaves it out unless asked. The stage SECTION_MAP (version 5) gives existing books the new
-- kind; the CHUNK stage then updates the kind of the chunks it keeps (their embeddings are reused).
ALTER TABLE section DROP CONSTRAINT section_kind_check;
ALTER TABLE section ADD CONSTRAINT section_kind_check
    CHECK (kind IN ('FRONT_MATTER', 'CONTENTS', 'PART', 'CHAPTER', 'SECTION', 'APPENDIX', 'BIBLIOGRAPHY', 'INDEX',
                    'GLOSSARY', 'BACK_MATTER', 'PUBLISHER_MATTER'));
ALTER TABLE chunk DROP CONSTRAINT chunk_section_kind_check;
ALTER TABLE chunk ADD CONSTRAINT chunk_section_kind_check
    CHECK (section_kind IN ('FRONT_MATTER', 'CONTENTS', 'PART', 'CHAPTER', 'SECTION', 'APPENDIX', 'BIBLIOGRAPHY',
                            'INDEX', 'GLOSSARY', 'BACK_MATTER', 'PUBLISHER_MATTER'));
