import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { processingHandler, sampleBook, sampleProcessing, type ProcessingState } from '../../test/handlers'
import { queryKeys } from '../../shared/queryKeys'
import { server } from '../../test/server'
import { ProcessingPanel } from './ProcessingPanel'

function renderPanel() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <MantineProvider>
      <QueryClientProvider client={client}>
        <ProcessingPanel bookId={sampleBook.id} />
      </QueryClientProvider>
    </MantineProvider>,
  )
}

const running: ProcessingState = {
  ...sampleProcessing,
  indexingStatus: 'RUNNING',
  stages: sampleProcessing.stages.map((s) =>
    s.stage === 'EXTRACT_TEXT'
      ? { ...s, status: 'RUNNING', finishedAt: null, summary: null }
      : s.stage === 'PAGE_LABELS' || s.stage === 'TOC_LOCATE'
        ? { ...s, status: 'PENDING', startedAt: null, finishedAt: null, summary: null }
        : s,
  ),
}

/**
 * The panel polls every 2 s (30 s while a model batch is awaited). The tests that look at polling run on fake time that
 * also follows the real clock, so that requests and renders still complete, and move it forward instead of waiting.
 */
function fakeTime() {
  vi.useFakeTimers({ shouldAdvanceTime: true })
}

async function passTime(ms: number) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms)
  })
}

describe('ProcessingPanel', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('lists the stages with status, findings and duration', async () => {
    server.use(processingHandler())
    renderPanel()

    const extract = await screen.findByTestId('stage-EXTRACT_TEXT')
    expect(within(extract).getByText('Extract text')).toBeInTheDocument()
    expect(within(extract).getByTestId('stage-status')).toHaveTextContent('Done')
    expect(within(extract).getByTestId('stage-detail')).toHaveTextContent('560 pages, 1,203,455 characters')
    expect(within(extract).getByText('5.0 s')).toBeInTheDocument()
    expect(screen.getByTestId('processing-progress')).toHaveTextContent('4 of 4 stages finished')
  })

  it('shows running and waiting stages', async () => {
    server.use(processingHandler(running))
    renderPanel()

    expect(await screen.findByTestId('processing-progress')).toHaveTextContent('1 of 4 stages finished')
    expect(within(screen.getByTestId('stage-EXTRACT_TEXT')).getByTestId('stage-status')).toHaveTextContent('Running')
    expect(within(screen.getByTestId('stage-PAGE_LABELS')).getByTestId('stage-status')).toHaveTextContent('Waiting')
  })

  it('polls while processing and stops once the book is ready', async () => {
    fakeTime()
    let calls = 0
    server.use(
      http.get('/api/books/:id/processing', () => {
        calls += 1
        return HttpResponse.json(calls === 1 ? running : sampleProcessing)
      }),
    )
    renderPanel()

    expect(await screen.findByTestId('processing-progress')).toHaveTextContent('1 of 4 stages finished')
    await passTime(2000)
    await waitFor(() => expect(screen.getByTestId('processing-progress')).toHaveTextContent('4 of 4 stages finished'))
    const settledCalls = calls
    await passTime(2500)
    expect(calls).toBe(settledCalls)
  })

  it('labels the classification stage and says it does not hold up questions', async () => {
    server.use(
      processingHandler({
        ...sampleProcessing,
        stages: [
          ...sampleProcessing.stages,
          {
            stage: 'CLASSIFY',
            after: ['CHUNK'],
            status: 'DONE',
            attempts: 1,
            enrichment: true,
            waitingForOwner: false,
            startedAt: '2026-11-28T10:01:00Z',
            finishedAt: '2026-11-28T10:01:04Z',
            summary: '3 tags and 1 category assigned',
            error: null,
          },
        ],
      }),
    )
    renderPanel()

    const classify = await screen.findByTestId('stage-CLASSIFY')
    expect(within(classify).getByText('Tags and categories')).toBeInTheDocument()
    expect(within(classify).getByTestId('stage-enrichment')).toHaveTextContent('does not hold up questions')
    expect(within(classify).getByTestId('stage-detail')).toHaveTextContent('3 tags and 1 category assigned')
  })

  it('keeps polling after the book is ready while the classification still runs', async () => {
    fakeTime()
    let calls = 0
    const classifying = (status: string) => ({
      ...sampleProcessing,
      stages: [
        ...sampleProcessing.stages,
        { stage: 'CLASSIFY', after: ['CHUNK'], status, attempts: 0, enrichment: true, waitingForOwner: false, error: null },
      ],
    })
    server.use(
      http.get('/api/books/:id/processing', () => {
        calls += 1
        return HttpResponse.json(classifying(calls === 1 ? 'RUNNING' : 'DONE'))
      }),
    )
    renderPanel()

    expect(await screen.findByTestId('stage-CLASSIFY')).toBeInTheDocument()
    await passTime(2000)
    await waitFor(() =>
      expect(within(screen.getByTestId('stage-CLASSIFY')).getByTestId('stage-status')).toHaveTextContent('Done'),
    )
  })

  it('refreshes the references and the book when the knowledge stages finish', async () => {
    const stage = (name: string, after: string[]) => ({
      stage: name,
      after,
      status: 'DONE',
      attempts: 1,
      enrichment: true,
      waitingForOwner: false,
      error: null,
      finishedAt: '2026-11-28T10:05:00Z',
    })
    server.use(
      processingHandler({
        ...sampleProcessing,
        stages: [
          ...sampleProcessing.stages,
          stage('LINK_KNOWLEDGE', ['EXTRACT_KNOWLEDGE']),
          stage('OVERLAP', ['LINK_KNOWLEDGE']),
        ],
      }),
    )
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    client.setQueryData(queryKeys.bookReferences(sampleBook.id), { references: [] })
    client.setQueryData(queryKeys.bookCitedBy(sampleBook.id), { citedBy: [] })
    client.setQueryData(queryKeys.book(sampleBook.id), sampleBook)
    render(
      <MantineProvider>
        <QueryClientProvider client={client}>
          <ProcessingPanel bookId={sampleBook.id} />
        </QueryClientProvider>
      </MantineProvider>,
    )

    await waitFor(() => {
      expect(client.getQueryState(queryKeys.bookReferences(sampleBook.id))?.isInvalidated).toBe(true)
      expect(client.getQueryState(queryKeys.bookCitedBy(sampleBook.id))?.isInvalidated).toBe(true)
    })
  })

  it('polls slowly while a model batch is awaited instead of every two seconds', async () => {
    fakeTime()
    let calls = 0
    server.use(
      http.get('/api/books/:id/processing', () => {
        calls += 1
        return HttpResponse.json({ ...running, indexingStatus: 'AWAITING_BATCH' })
      }),
    )
    renderPanel()

    expect(await screen.findByTestId('processing-progress')).toBeInTheDocument()
    await passTime(4500)
    expect(calls).toBe(1)
    await passTime(26_000)
    await waitFor(() => expect(calls).toBe(2))
  })

  it('stops polling when nothing can go on without the owner and says what is waited for', async () => {
    fakeTime()
    let calls = 0
    const undecided: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'BATCH_INCOMPLETE',
      indexingMode: 'BATCH',
      stages: [
        ...sampleProcessing.stages.map((s) => (s.stage === 'EMBED' ? { ...s, status: 'BATCH_INCOMPLETE' } : s)),
        {
          stage: 'CLASSIFY',
          after: ['CHUNK'],
          status: 'PENDING',
          attempts: 0,
          enrichment: true,
          waitingForOwner: true,
          summary: 'Waiting: waiting for your decision on the batch indexing of this book',
          error: null,
        },
      ],
    }
    server.use(
      http.get('/api/books/:id/processing', () => {
        calls += 1
        return HttpResponse.json(undecided)
      }),
    )
    renderPanel()

    const classify = await screen.findByTestId('stage-CLASSIFY')
    expect(within(classify).getByTestId('stage-waiting-owner')).toHaveTextContent('Waiting for your decision')
    expect(within(classify).getByTestId('stage-classify-online')).toHaveTextContent('about 4 small calls')
    await passTime(2600)
    expect(calls).toBe(1)
  })

  it('shows the stages behind a failed one as waiting for it', async () => {
    const failed: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'FAILED',
      stages: sampleProcessing.stages.map((s) =>
        s.stage === 'EXTRACT_TEXT'
          ? { ...s, status: 'FAILED', error: 'IOException: broken PDF' }
          : s.stage === 'PAGE_LABELS'
            ? { ...s, status: 'BLOCKED', summary: null }
            : s,
      ),
    }
    server.use(processingHandler(failed))
    renderPanel()

    const labels = await screen.findByTestId('stage-PAGE_LABELS')
    expect(within(labels).getByTestId('stage-status')).toHaveTextContent('Waiting for a failed stage')
  })

  it('offers a retry for failed stages and shows the error', async () => {
    const failed: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'FAILED',
      stages: sampleProcessing.stages.map((s) =>
        s.stage === 'EXTRACT_TEXT' ? { ...s, status: 'FAILED', attempts: 3, error: 'IOException: broken PDF' } : s,
      ),
    }
    let retried = false
    server.use(
      processingHandler(failed),
      http.post('/api/books/:id/processing/retry', () => {
        retried = true
        return HttpResponse.json(running)
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    expect(await screen.findByText('IOException: broken PDF')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Retry failed stages' }))

    await waitFor(() => expect(retried).toBe(true))
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Retry failed stages' })).not.toBeInTheDocument())
  })

  it('shows a degraded stage with its reason and offers a retry', async () => {
    const degraded: ProcessingState = {
      ...sampleProcessing,
      indexingStatus: 'READY',
      stages: sampleProcessing.stages.map((s) =>
        s.stage === 'TOC_LOCATE' ? { ...s, degradedReason: 'the contents-page decision failed (MODEL_VENDOR_UNAVAILABLE)' } : s,
      ),
    }
    let retried = false
    server.use(
      processingHandler(degraded),
      http.post('/api/books/:id/processing/retry', () => {
        retried = true
        return HttpResponse.json(sampleProcessing)
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    const row = await screen.findByTestId('stage-TOC_LOCATE')
    expect(within(row).getByTestId('stage-status')).toHaveTextContent('Done, degraded')
    expect(within(row).getByTestId('stage-degraded')).toHaveTextContent('MODEL_VENDOR_UNAVAILABLE')
    expect(screen.getByTestId('processing-progress')).toHaveTextContent('4 of 4 stages finished')
    await user.click(screen.getByRole('button', { name: 'Retry degraded stages' }))

    await waitFor(() => expect(retried).toBe(true))
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Retry degraded stages' })).not.toBeInTheDocument())
  })

  const awaiting: ProcessingState = {
    ...running,
    indexingStatus: 'AWAITING_BATCH',
    indexingMode: 'BATCH',
    stages: running.stages.map((s) =>
      s.stage === 'EXTRACT_TEXT'
        ? {
            ...s,
            status: 'AWAITING_BATCH',
            summary: "Waiting for the vendor's batch results",
            batch: {
              vendor: 'anthropic',
              submittedAt: '2026-11-28T12:04:00Z',
              expiresAt: '2026-11-29T12:04:00Z',
              batches: 1,
              requests: 5,
              done: 2,
              failed: 1,
              detail: 'The last status check failed: MODEL_CALL_FAILED',
            },
          }
        : s,
    ),
  }

  it('says when the batch was submitted and how many requests the vendor has answered', async () => {
    server.use(processingHandler(awaiting))
    renderPanel()

    const row = await screen.findByTestId('stage-EXTRACT_TEXT')
    expect(within(row).getByTestId('stage-status')).toHaveTextContent('Awaiting batch')
    const text = within(row).getByTestId('stage-batch')
    expect(text).toHaveTextContent('Indexing pending: batch submitted')
    expect(text).toHaveTextContent('at anthropic, 2 of 5 requests done, 1 to be asked again')
    expect(within(row).getByTestId('stage-batch-detail')).toHaveTextContent('status check failed')
    expect(screen.getByTestId('indexing-mode-value')).toHaveTextContent('batch')
  })

  it('switches a waiting batch book to synchronous indexing', async () => {
    let body: unknown = null
    server.use(
      processingHandler(awaiting),
      http.post('/api/books/:id/indexing', async ({ request }) => {
        body = await request.json()
        return HttpResponse.json({ ...running, indexingMode: 'SYNC' })
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Switch to synchronous indexing' }))

    await waitFor(() => expect(body).toEqual({ mode: 'SYNC' }))
    await waitFor(() => expect(screen.getByTestId('indexing-mode-value')).toHaveTextContent('synchronous'))
    expect(screen.getByRole('button', { name: 'Switch to batch indexing' })).toBeInTheDocument()
  })

  const undecided: ProcessingState = {
    ...awaiting,
    indexingStatus: 'BATCH_INCOMPLETE',
    stages: awaiting.stages.map((s) =>
      s.stage === 'EXTRACT_TEXT'
        ? {
            ...s,
            status: 'BATCH_INCOMPLETE',
            summary: 'Batch indexing could not finish: the vendor did not answer every request in 3 rounds of batches, 2 of 5 requests done',
          }
        : s,
    ),
  }

  it('asks the owner to decide when batch indexing could not finish, and does not poll on', async () => {
    server.use(processingHandler(undecided))
    renderPanel()

    expect(await screen.findByTestId('batch-decision-text')).toHaveTextContent('2 of 5 requests done')
    expect(within(screen.getByTestId('stage-EXTRACT_TEXT')).getByTestId('stage-status')).toHaveTextContent(
      'Needs your decision',
    )
    expect(screen.getByRole('button', { name: 'Try the batch again' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Finish with synchronous indexing (full price)' })).toBeInTheDocument()
    expect(screen.queryByTestId('switch-indexing-mode')).not.toBeInTheDocument()
  })

  it('finishes with synchronous indexing when the owner chooses it', async () => {
    let body: unknown = null
    server.use(
      processingHandler(undecided),
      http.post('/api/books/:id/indexing', async ({ request }) => {
        body = await request.json()
        return HttpResponse.json({ ...running, indexingMode: 'SYNC' })
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Finish with synchronous indexing (full price)' }))

    await waitFor(() => expect(body).toEqual({ mode: 'SYNC' }))
    await waitFor(() => expect(screen.queryByTestId('batch-decision')).not.toBeInTheDocument())
  })

  it('tries the batch again when the owner chooses it', async () => {
    let retried = false
    server.use(
      processingHandler(undecided),
      http.post('/api/books/:id/processing/retry', () => {
        retried = true
        return HttpResponse.json(awaiting)
      }),
    )
    renderPanel()
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Try the batch again' }))

    await waitFor(() => expect(retried).toBe(true))
    await waitFor(() => expect(screen.queryByTestId('batch-decision')).not.toBeInTheDocument())
  })

  it('offers no switch once indexing has finished', async () => {
    server.use(processingHandler())
    renderPanel()

    expect(await screen.findByTestId('indexing-mode-value')).toHaveTextContent('synchronous')
    expect(screen.queryByTestId('switch-indexing-mode')).not.toBeInTheDocument()
  })

  it('explains a PDF without a text layer', async () => {
    server.use(processingHandler({ ...sampleProcessing, indexingStatus: 'NO_TEXT_LAYER' }))
    renderPanel()

    expect(await screen.findByTestId('no-text-layer')).toHaveTextContent('no text layer')
  })
})
