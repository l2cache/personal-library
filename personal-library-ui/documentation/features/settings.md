# Owner settings

The part of the Settings page that holds the owner's own settings, the vendor switch per role and the embedding spaces. The model and prompt panels of the same page are in
[system-llm-calls.md](system-llm-calls.md).

## Code locations

- `src/features/settings/LanguagePanel.tsx` - the "Explanation language" panel; `useUserSettings.ts` - `useUserSettings`
  (`GET /api/settings`) and `useUpdateUserSettings` (`PUT /api/settings`, the saved value goes into the query cache).
- `SettingsPage.tsx` puts the panel above the model panel.
- Tests: `SettingsPage.test.tsx` (saving, clearing, a refusal); `e2e/intents.spec.ts` (the setting is used by a translation).

## Explanation language

A text field with a Save button. The language is what "Translate and explain" writes in; left empty, an explanation follows
the language of the question. The value is saved with the button, not on every keystroke; the button is disabled while
nothing differs from the saved value; an empty field clears the setting. The service validates the value (a language name or
tag of at most 40 characters: letters, digits, spaces, hyphens, apostrophes, underscores); a refusal
(`LANGUAGE_INVALID`) is shown under the field. The composer shows the saved language as the placeholder of its language field
([conversations.md](conversations.md#settings-and-what-is-sent)).

## Vendor per role

`RoleSwitchPanel.tsx` (inside `ModelsPanel`, above "Classification decisions"): one row per role of `roleEffects`
(generation, classification) with what the files request, a select "Use instead" (default, or any catalog model of the
role; `useSwitchRole` sends `PUT`/`DELETE /api/models/roles/{role}` and puts the answered overview into the `models` query),
what is requested after the switch and who answers, with a "substituted" badge (the reason as its title) or the problem
when no vendor can answer. A switch that comes from the configuration says so. A refusal (`ROLE_SWITCH_INVALID`) is shown
above the table. Tests: `RoleSwitch.test.tsx`.

## Embedding spaces

`EmbeddingSpacesPanel.tsx` (`useEmbeddingSpaces.ts`, `GET /api/embedding-spaces`) below the models: a row per embedding model of
the catalog with its status (active, backfilling, inactive: keeps its vectors, available: never used), how many books are
ready for questions in it, and a button "Switch to this space" / "Switch back to this space" (disabled with the reason
when the model cannot be called as itself, for example no API key). A switch under way shows the progress of the books and of
the concepts, the tokens sent so far and still to embed (the cost), books whose embedding failed (with links to their pages) and the reason the switch
does not advance; the list is read again every three seconds while one runs. "Cancel the switch" ends it. When the active space replaced another because that one's API key is missing, an alert says so and names the space to switch
back to once the key is restored; when no embedding model can be called at all, an alert gives the reason. The cost note
comes from the service. An inactive space that holds vectors (`holdsVectors`) has a "Delete" button; it opens a dialog that counts what the space
holds (`GET /api/embedding-spaces/{vendor}/{model}/holdings`, `useSpaceHoldings`), names the space and the number of chunk and
concept vectors that will be deleted and says that switching back later embeds the library again at the vendor's cost.
"Delete the vectors" (enabled once the counts are there) calls `DELETE /api/embedding-spaces/{vendor}/{model}`
(`useDeleteSpace`), shows "Deleting" meanwhile, keeps the dialog open with the service's message on a refusal (409, for example
a switch under way) and on success closes it and shows an alert with what was freed; the space then holds nothing and has no
Delete button. Tests: `EmbeddingSpaces.test.tsx`; `e2e/switching.spec.ts`.
