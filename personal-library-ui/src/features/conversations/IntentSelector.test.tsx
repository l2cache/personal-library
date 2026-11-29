import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import type { ScopeKind } from '../../api/client'
import { IntentSelector } from './IntentSelector'
import { INTENTS, inputsOf, inputsReady, intentBlocked, intentLabel, type ComposerIntent } from './intents'
import { renderWithProviders } from './testRender'

function Harness({ scopeKind, settingsLanguage }: { scopeKind?: ScopeKind; settingsLanguage?: string | null }) {
  const [intent, setIntent] = useState<ComposerIntent>('AUTO')
  const [problem, setProblem] = useState('')
  const [language, setLanguage] = useState('')
  return (
    <>
      <IntentSelector
        intent={intent}
        problem={problem}
        language={language}
        scopeKind={scopeKind}
        settingsLanguage={settingsLanguage}
        onIntent={setIntent}
        onProblem={setProblem}
        onLanguage={setLanguage}
      />
      <output data-testid="state">{JSON.stringify({ intent, problem, language })}</output>
    </>
  )
}

async function open(user: ReturnType<typeof userEvent.setup>) {
  await user.click(screen.getByTestId('intent-select'))
}

describe('IntentSelector', () => {
  it('starts on Auto and offers Auto and every intent', async () => {
    renderWithProviders(<Harness scopeKind="BOOK" />)
    const user = userEvent.setup()

    expect(screen.getByTestId('intent-select')).toHaveValue('Auto')
    expect(screen.getByTestId('intent-hint')).toHaveTextContent('chosen from your question')
    await open(user)
    expect((await screen.findAllByRole('option')).map((o) => o.textContent)).toEqual(INTENTS.map((i) => i.label))
  })

  it('asks for the problem of an Apply question and for the language of a Translate question', async () => {
    renderWithProviders(<Harness scopeKind="BOOK" settingsLanguage="German" />)
    const user = userEvent.setup()

    await open(user)
    await user.click(await screen.findByRole('option', { name: 'Apply to a problem' }))
    await user.type(screen.getByTestId('intent-problem'), 'Orders break')
    expect(screen.getByTestId('state')).toHaveTextContent('"problem":"Orders break"')
    expect(screen.queryByTestId('intent-language')).not.toBeInTheDocument()

    await open(user)
    await user.click(await screen.findByRole('option', { name: 'Translate and explain' }))
    expect(screen.queryByTestId('intent-problem')).not.toBeInTheDocument()
    expect(screen.getByTestId('intent-language')).toHaveAttribute('placeholder', 'From your settings (German)')
  })

  it('does not offer a summary for a scope that is not one book or one section, and says why', async () => {
    renderWithProviders(<Harness scopeKind="SELECTED_BOOKS" />)
    const user = userEvent.setup()

    await open(user)
    expect(await screen.findByRole('option', { name: 'Summarize' })).toHaveAttribute('data-combobox-disabled', 'true')
  })
})

describe('intents', () => {
  it('knows what each intent needs', () => {
    expect(intentBlocked('SUMMARIZE', 'LIBRARY')).toMatch(/one book/)
    expect(intentBlocked('SUMMARIZE', 'SECTION')).toBeNull()
    expect(intentBlocked('ANSWER', 'LIBRARY')).toBeNull()
    expect(inputsReady('APPLY', '  ')).toBe(false)
    expect(inputsReady('APPLY', 'x')).toBe(true)
    expect(inputsReady('ANSWER', '')).toBe(true)
    expect(inputsOf('APPLY', ' Problem ', 'German')).toEqual({ problem: 'Problem' })
    expect(inputsOf('TRANSLATE_EXPLAIN', 'p', ' German ')).toEqual({ language: 'German' })
    expect(inputsOf('TRANSLATE_EXPLAIN', 'p', ' ')).toBeUndefined()
    expect(inputsOf('ANSWER', 'p', 'German')).toBeUndefined()
    expect(intentLabel('TRANSLATE_EXPLAIN')).toBe('Translate and explain')
  })
})
