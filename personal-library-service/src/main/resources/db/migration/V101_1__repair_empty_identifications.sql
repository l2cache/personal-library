-- A book whose model answer was empty used to be recorded as IDENTIFIED although nothing came from the model. A book
-- is identified only with an owner- or model-sourced title, so those books go back to FALLBACK (and can be identified
-- again). `version` is bumped so that clients holding the old representation revalidate.
UPDATE book
SET identification_state = 'FALLBACK',
    identification_failure = 'The model returned no title (repaired: the earlier empty answer was recorded as identified)',
    version = version + 1,
    updated_at = now()
WHERE identification_state = 'IDENTIFIED'
  AND title_source IN ('FILENAME', 'PDF_METADATA')
  AND coalesce(subtitle_source, '') <> 'MODEL'
  AND coalesce(edition_source, '') <> 'MODEL'
  AND coalesce(publisher_source, '') <> 'MODEL'
  AND coalesce(year_source, '') <> 'MODEL'
  AND coalesce(isbn_source, '') <> 'MODEL'
  AND coalesce(language_source, '') <> 'MODEL'
  AND coalesce(description_source, '') <> 'MODEL'
  AND coalesce(authors_source, '') <> 'MODEL';

UPDATE book_card c
SET identification_state = b.identification_state
FROM book b
WHERE b.id = c.book_id AND c.identification_state <> b.identification_state;
