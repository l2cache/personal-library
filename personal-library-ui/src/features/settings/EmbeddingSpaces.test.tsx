import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { App } from '../../app/App'
import {
  embeddingSpacesHandler,
  modelsHandler,
  promptsHandler,
  sampleSpaces,
  userSettingsHandlers,
  type EmbeddingSpaces,
} from '../../test/handlers'
import { server } from '../../test/server'

function renderSettings() {
  return render(
    <MemoryRouter initialEntries={['/settings']}>
      <App />
    </MemoryRouter>,
  )
}

const filling: EmbeddingSpaces = {
  ...sampleSpaces,
  backfillingKey: 'openai/text-embedding-3-small',
  spaces: [
    sampleSpaces.spaces[0]!,
    {
      ...sampleSpaces.spaces[1]!,
      status: 'BACKFILLING',
      booksReady: 1,
      backfill: {
        startedAt: '2026-12-01T10:00:00Z',
        booksTotal: 3,
        booksReady: 1,
        booksFailed: 0,
        failedBookIds: [],
        chunksTotal: 900,
        chunksEmbedded: 300,
        tokensToEmbed: 120_000,
        tokensSpent: 60_000,
        parts: [{ name: 'concepts', done: 4, total: 10 }],
        problem: null,
      },
    },
  ],
}

describe('Embedding spaces', () => {
  it('shows the active space and the cost note, and starts a switch', async () => {
    const activated: string[] = []
    server.use(
      modelsHandler(),
      promptsHandler(),
      ...userSettingsHandlers(null),
      embeddingSpacesHandler(),
      http.post('/api/embedding-spaces/:vendor/:model/activate', ({ params }) => {
        activated.push(`${String(params.vendor)}/${String(params.model)}`)
        return HttpResponse.json(filling)
      }),
    )
    renderSettings()
    const user = userEvent.setup()

    expect(await screen.findByTestId('space-status-voyage/voyage-4')).toHaveTextContent('active')
    expect(screen.getByTestId('spaces-cost-note')).toHaveTextContent('vendor bills')
    await user.click(screen.getByTestId('activate-openai/text-embedding-3-small'))

    await waitFor(() => expect(activated).toEqual(['openai/text-embedding-3-small']))
    const progress = await screen.findByTestId('backfill-progress')
    expect(progress).toHaveTextContent('1 of 3 books ready')
    expect(progress).toHaveTextContent('concepts: 4 of 10 embedded')
    expect(screen.getByTestId('backfill-cost')).toHaveTextContent('60,000 tokens')
    expect(screen.getByTestId('backfill-cost')).toHaveTextContent('120,000 tokens still to embed')
  })

  it('shows the message when the switch is busy', async () => {
    server.use(
      modelsHandler(),
      promptsHandler(),
      ...userSettingsHandlers(null),
      embeddingSpacesHandler(),
      http.post('/api/embedding-spaces/:vendor/:model/activate', () =>
        HttpResponse.json(
          { code: 'EMBEDDING_SWITCH_BUSY', detail: 'The embedding switch is busy embedding a batch; try again in a moment.' },
          { status: 409 },
        ),
      ),
    )
    renderSettings()
    const user = userEvent.setup()

    await user.click(await screen.findByTestId('activate-openai/text-embedding-3-small'))

    expect(await screen.findByTestId('spaces-error')).toHaveTextContent('try again in a moment')
  })

  it('cancels a switch under way and keeps the active space', async () => {
    let cancelled = 0
    server.use(
      modelsHandler(),
      promptsHandler(),
      ...userSettingsHandlers(null),
      embeddingSpacesHandler(filling),
      http.post('/api/embedding-spaces/backfill/cancel', () => {
        cancelled++
        return HttpResponse.json({ ...sampleSpaces, spaces: [sampleSpaces.spaces[0]!, { ...sampleSpaces.spaces[1]!, status: 'INACTIVE' }] })
      }),
    )
    renderSettings()
    const user = userEvent.setup()

    await user.click(await screen.findByTestId('cancel-switch'))

    await waitFor(() => expect(cancelled).toBe(1))
    expect(await screen.findByTestId('activate-openai/text-embedding-3-small')).toHaveTextContent('Switch back')
    expect(screen.queryByTestId('backfill-progress')).not.toBeInTheDocument()
  })

  it('explains a space that cannot be called and shows a refusal', async () => {
    const unavailable: EmbeddingSpaces = {
      ...sampleSpaces,
      spaces: [
        sampleSpaces.spaces[0]!,
        { ...sampleSpaces.spaces[1]!, callable: false, unavailableReason: 'No API key for openai' },
      ],
    }
    server.use(modelsHandler(), promptsHandler(), ...userSettingsHandlers(null), embeddingSpacesHandler(unavailable))
    renderSettings()

    expect(await screen.findByTestId('unavailable-openai/text-embedding-3-small')).toHaveTextContent('No API key')
    expect(screen.getByTestId('activate-openai/text-embedding-3-small')).toBeDisabled()
  })

  it('says that the active space fell back because a key is missing', async () => {
    const fellBack: EmbeddingSpaces = {
      ...sampleSpaces,
      activeKey: 'openai/text-embedding-3-small',
      fellBackFrom: 'voyage/voyage-4',
      spaces: [
        { ...sampleSpaces.spaces[1]!, status: 'ACTIVE', booksReady: 3 },
        { ...sampleSpaces.spaces[0]!, status: 'INACTIVE', callable: false, unavailableReason: 'No API key for voyage' },
      ],
    }
    server.use(modelsHandler(), promptsHandler(), ...userSettingsHandlers(null), embeddingSpacesHandler(fellBack))
    renderSettings()

    expect(await screen.findByTestId('spaces-fallback')).toHaveTextContent('voyage/voyage-4 cannot be called')
    expect(screen.getByTestId('activate-voyage/voyage-4')).toBeDisabled()
  })

  it('shows why a switch does not advance', async () => {
    const stuck: EmbeddingSpaces = {
      ...filling,
      spaces: [
        filling.spaces[0]!,
        {
          ...filling.spaces[1]!,
          backfill: { ...filling.spaces[1]!.backfill!, booksFailed: 2, failedBookIds: ['0196a000-0000-7000-8000-000000000001'], problem: 'Embedding the concepts failed: 429' },
        },
      ],
    }
    server.use(modelsHandler(), promptsHandler(), ...userSettingsHandlers(null), embeddingSpacesHandler(stuck))
    renderSettings()

    expect(await screen.findByTestId('backfill-failed')).toHaveTextContent('2 books failed')
    expect(screen.getByTestId('backfill-problem')).toHaveTextContent('429')
  })

  describe('deleting an inactive space', () => {
    const holding: EmbeddingSpaces = {
      ...sampleSpaces,
      spaces: [
        sampleSpaces.spaces[0]!,
        {
          ...sampleSpaces.spaces[1]!,
          status: 'INACTIVE',
          booksReady: 3,
          holdsVectors: true,
        },
      ],
    }
    const emptied: EmbeddingSpaces = {
      ...holding,
      spaces: [
        holding.spaces[0]!,
        { ...holding.spaces[1]!, booksReady: 0, holdsVectors: false },
      ],
    }
    const key = 'openai/text-embedding-3-small'
    const held = { chunkVectors: 625, conceptVectors: 397, tagVectors: 4, approxBytes: 12_000_000 }
    const holdingsHandler = http.get('/api/embedding-spaces/:vendor/:model/holdings', () => HttpResponse.json(held))

    it('offers Delete only for an inactive space that holds vectors', async () => {
      server.use(modelsHandler(), promptsHandler(), ...userSettingsHandlers(null), embeddingSpacesHandler(emptied))
      renderSettings()

      expect(await screen.findByTestId(`space-${key}`)).toBeInTheDocument()
      expect(screen.queryByTestId(`delete-${key}`)).not.toBeInTheDocument()
      expect(screen.queryByTestId('delete-voyage/voyage-4')).not.toBeInTheDocument()
    })

    it('confirms with the counts and the cost, deletes and shows the result', async () => {
      const deleted: string[] = []
      server.use(
        modelsHandler(),
        promptsHandler(),
        ...userSettingsHandlers(null),
        embeddingSpacesHandler(holding),
        holdingsHandler,
        http.delete('/api/embedding-spaces/:vendor/:model', ({ params }) => {
          deleted.push(`${String(params.vendor)}/${String(params.model)}`)
          return HttpResponse.json({
            key,
            deleted: held,
            overview: emptied,
          })
        }),
      )
      renderSettings()
      const user = userEvent.setup()

      await user.click(await screen.findByTestId(`delete-${key}`))
      const dialog = await screen.findByRole('dialog')
      expect(await screen.findByTestId('delete-counts')).toHaveTextContent('625 chunk vectors and 397 concept vectors')
      expect(dialog).toHaveTextContent(key)
      expect(dialog).toHaveTextContent("embedding the whole library again, at the vendor's cost")
      expect(deleted).toEqual([])
      await user.click(screen.getByTestId('confirm-delete'))

      await waitFor(() => expect(deleted).toEqual([key]))
      expect(await screen.findByTestId('delete-result')).toHaveTextContent('625 chunk vectors')
      expect(screen.queryByTestId(`delete-${key}`)).not.toBeInTheDocument()
    })

    it('keeps the dialog open and shows the refusal of the server', async () => {
      server.use(
        modelsHandler(),
        promptsHandler(),
        ...userSettingsHandlers(null),
        embeddingSpacesHandler(holding),
        holdingsHandler,
        http.delete('/api/embedding-spaces/:vendor/:model', () =>
          HttpResponse.json(
            { code: 'EMBEDDING_SPACE_BACKFILLING', detail: 'It is being filled by a switch. Cancel the switch first.' },
            { status: 409 },
          ),
        ),
      )
      renderSettings()
      const user = userEvent.setup()

      await user.click(await screen.findByTestId(`delete-${key}`))
      await screen.findByTestId('delete-counts')
      await user.click(await screen.findByTestId('confirm-delete'))

      expect(await screen.findByTestId('delete-error')).toHaveTextContent('Cancel the switch first')
    })

    it('does nothing when the dialog is cancelled', async () => {
      let calls = 0
      server.use(
        modelsHandler(),
        promptsHandler(),
        ...userSettingsHandlers(null),
        embeddingSpacesHandler(holding),
        holdingsHandler,
        http.delete('/api/embedding-spaces/:vendor/:model', () => {
          calls += 1
          return HttpResponse.json({}, { status: 500 })
        }),
      )
      renderSettings()
      const user = userEvent.setup()

      await user.click(await screen.findByTestId(`delete-${key}`))
      await user.click(await screen.findByRole('button', { name: 'Cancel' }))

      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      expect(calls).toBe(0)
    })
  })
})
