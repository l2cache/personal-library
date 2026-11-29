# Owner settings

The part of the Settings page that holds the owner's own settings. The model and prompt panels of the same page are in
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
