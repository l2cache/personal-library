import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, useLocation, useNavigate } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { App } from '../../app/App'
import { citation } from '../conversations/fixtures'
import { readerHandlers, sampleBook } from '../../test/handlers'
import { server } from '../../test/server'

const mocks = vi.hoisted(() => ({
  getPage: vi.fn(),
  cleanup: vi.fn(),
  getPageIndex: vi.fn(),
  getViewport: vi.fn(),
}))

vi.mock('./pdfjs', () => {
  const page = {
    getViewport: (options: { scale: number }) => {
      mocks.getViewport(options)
      return { width: 100 * options.scale, height: 140 * options.scale, rotation: 0, scale: options.scale }
    },
    render: () => ({ promise: Promise.resolve(), cancel: () => {} }),
    streamTextContent: () => ({}),
    cleanup: mocks.cleanup,
  }
  const pdf = {
    numPages: 20,
    getPage: (n: number) => {
      mocks.getPage(n)
      return Promise.resolve(page)
    },
    getOutline: () =>
      Promise.resolve([
        { title: 'Chapter 1', dest: [3], items: [] },
        { title: 'Broken', dest: [{ num: 99, gen: 0 }], items: [] },
      ]),
    getDestination: () => Promise.resolve(null),
    getPageIndex: mocks.getPageIndex,
  }
  return {
    getDocument: () => ({ promise: Promise.resolve(pdf), destroy: () => Promise.resolve() }),
    TextLayer: class {
      render() {
        return Promise.resolve()
      }
      cancel() {}
    },
  }
})

beforeEach(() => {
  mocks.getPage.mockClear()
  mocks.cleanup.mockClear()
  mocks.getViewport.mockClear()
  mocks.getPageIndex.mockReset().mockRejectedValue(new Error('Invalid page reference'))
})

/** Shows the current URL and offers a "history back" button, so tests can observe both. */
function Probe() {
  const location = useLocation()
  const navigate = useNavigate()
  return (
    <>
      <output data-testid="url">{location.pathname + location.search}</output>
      <button onClick={() => void navigate(-1)}>history back</button>
    </>
  )
}

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={['/', path]} initialIndex={1}>
      <Probe />
      <App />
    </MemoryRouter>,
  )
}

const labels = Array.from({ length: 20 }, (_, i) => (i < 4 ? ['i', 'ii', 'iii', 'iv'][i]! : String(i - 3)))
const readUrl = (query = '') => `/books/${sampleBook.id}/read${query}`

async function indicator(text: string) {
  await screen.findByTestId('page-indicator')
  await waitFor(() => expect(screen.getByTestId('page-indicator')).toHaveTextContent(text))
}

describe('reader deep link', () => {
  it('opens the page given by ?page= and shows both page numbers', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=7'))

    await indicator('p. 3 · PDF 7')
    expect(mocks.getPage).toHaveBeenLastCalledWith(7)
    expect(screen.getByTestId('pdf-page')).toHaveAttribute('data-page-number', '7')
    expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=7'))
  })

  it.each(['999', '0', 'abc', '-3', '2.5'])('rewrites the invalid value %s to the page that is shown', async (value) => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl(`?page=${value}`))

    await indicator('p. i · PDF 1')
    await waitFor(() => expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=1')))
  })

  it('adds the page to a URL that has none', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl())

    await waitFor(() => expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=1')))
  })

  it('does not leave the corrected URL in history: Back leaves the reader, not an invalid page', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=999'))
    await waitFor(() => expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=1')))

    await userEvent.setup().click(screen.getByRole('button', { name: 'history back' }))
    expect(screen.getByTestId('url')).toHaveTextContent('/')
    expect(screen.getByTestId('url')).not.toHaveTextContent('read')
  })
})

describe('a passage link', () => {
  const rect = { x: 0.1, y: 0.2, width: 0.3, height: 0.05 }

  it('keeps the passage parameters when the owner moves to another page: the passage may run over a break', async () => {
    server.use(
      ...readerHandlers(sampleBook, labels),
      http.get(`/api/books/${sampleBook.id}/highlight`, () =>
        HttpResponse.json({ status: 'LOCATED', pages: [{ page: 7, rects: [rect] }, { page: 8, rects: [rect] }] }),
      ),
    )
    renderAt(readUrl('?page=7&hl=100-250&gen=3'))
    await indicator('p. 3 · PDF 7')
    expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=7&hl=100-250&gen=3'))

    await userEvent.setup().click(screen.getByRole('button', { name: 'Next' }))

    await indicator('p. 4 · PDF 8')
    expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=8&hl=100-250&gen=3'))
  })

  it('keeps `citation` too, and the Close button of the panel removes the passage from the address', async () => {
    server.use(
      ...readerHandlers(sampleBook, labels),
      http.get('/api/citations/c-1', () => HttpResponse.json(citation({ id: 'c-1', pdfPage: 7, pdfPageEnd: 7 }))),
    )
    renderAt(readUrl('?page=7&citation=c-1&hl=100-250&gen=3'))
    await indicator('p. 3 · PDF 7')
    expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=7&citation=c-1&hl=100-250&gen=3'))

    await userEvent.setup().click(await screen.findByRole('button', { name: 'Close the citation' }))

    expect(screen.getByTestId('url')).toHaveTextContent(readUrl('?page=7'))
    expect(screen.queryByTestId('reader-citation-panel')).not.toBeInTheDocument()
  })
})
describe('reader navigation', () => {
  it('moves with Next and Back steps through the visited pages', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=2'))
    await indicator('p. ii · PDF 2')
    const user = userEvent.setup()

    await user.click(screen.getByRole('button', { name: 'Next' }))
    await indicator('p. iii · PDF 3')
    await user.click(screen.getByRole('button', { name: 'Next' }))
    await indicator('p. iv · PDF 4')

    await user.click(screen.getByRole('button', { name: 'history back' }))
    await indicator('p. iii · PDF 3')
    await user.click(screen.getByRole('button', { name: 'history back' }))
    await indicator('p. ii · PDF 2')
  })

  it('turns pages with the arrow and page keys, except while typing in the page box', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=5'))
    await indicator('PDF 5')
    const user = userEvent.setup()

    await user.keyboard('{ArrowRight}')
    await indicator('PDF 6')
    await user.keyboard('{PageDown}')
    await indicator('PDF 7')
    await user.keyboard('{ArrowLeft}')
    await indicator('PDF 6')
    await user.keyboard('{PageUp}')
    await indicator('PDF 5')

    await user.click(screen.getByLabelText('Go to PDF page'))
    await user.keyboard('{ArrowRight}')
    expect(screen.getByTestId('page-indicator')).toHaveTextContent('PDF 5')
  })

  it('commits the page box on Enter and on blur, not on every key, and lets it be cleared', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=5'))
    await indicator('PDF 5')
    const user = userEvent.setup()
    const box = screen.getByLabelText('Go to PDF page')

    await user.clear(box)
    expect(box).toHaveValue('')
    await user.type(box, '1')
    expect(screen.getByTestId('page-indicator')).toHaveTextContent('PDF 5')
    await user.type(box, '2{Enter}')
    await indicator('PDF 12')
    expect(box).toHaveValue('12')

    await user.clear(box)
    await user.type(box, '15')
    await user.tab()
    await indicator('PDF 15')

    // An invalid entry is dropped and the box shows the current page again.
    await user.clear(box)
    await user.type(box, '99{Enter}')
    expect(screen.getByTestId('page-indicator')).toHaveTextContent('PDF 15')
    expect(box).toHaveValue('15')
  })

  it('scrolls the page area back to the top when the page changes', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=2'))
    await indicator('PDF 2')
    const area = screen.getByTestId('reader-scroll')
    area.scrollTop = 300

    await userEvent.setup().click(screen.getByRole('button', { name: 'Next' }))
    await indicator('PDF 3')
    expect(area.scrollTop).toBe(0)
  })

  it('releases the resources of a page that is no longer shown', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=2'))
    await indicator('PDF 2')

    await userEvent.setup().click(screen.getByRole('button', { name: 'Next' }))
    await indicator('PDF 3')
    await waitFor(() => expect(mocks.cleanup).toHaveBeenCalled())
  })
})

describe('reader zoom', () => {
  it('labels 100% as actual size (96 dpi) and scales the viewport from there', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=1'))
    await indicator('PDF 1')

    expect(screen.getByTestId('zoom-level')).toHaveTextContent('100%')
    await waitFor(() => expect(mocks.getViewport).toHaveBeenLastCalledWith({ scale: 96 / 72 }))

    await userEvent.setup().click(screen.getByRole('button', { name: 'Zoom in' }))
    expect(screen.getByTestId('zoom-level')).toHaveTextContent('125%')
    await waitFor(() => expect(mocks.getViewport).toHaveBeenLastCalledWith({ scale: 1.25 * (96 / 72) }))
  })
})

describe('reader outline', () => {
  it('follows an outline entry to its page and offers a download link', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl())

    await userEvent.setup().click(await screen.findByText('Chapter 1'))
    await indicator('PDF 4')
    expect(screen.getByRole('link', { name: 'Download' })).toHaveAttribute(
      'href',
      `/api/books/${sampleBook.id}/file?download=true`,
    )
  })

  it('reports an entry whose page reference cannot be resolved instead of failing', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(readUrl('?page=3'))

    await userEvent.setup().click(await screen.findByText('Broken'))
    expect(await screen.findByTestId('outline-problem')).toHaveTextContent('"Broken" points to a page that does not exist.')
    expect(screen.getByTestId('page-indicator')).toHaveTextContent('PDF 3')
  })
})

describe('reader summary', () => {
  it('opens the summary of the section the page is in and closes it again', async () => {
    const section = { sectionId: 'sec-1', parentId: null, ordinal: 0, depth: 0, kind: 'CHAPTER', title: 'Roots', printedPage: null }
    server.use(
      ...readerHandlers(sampleBook, labels),
      http.get(`/api/books/${sampleBook.id}/summaries`, () =>
        HttpResponse.json({
          state: 'DONE',
          detail: null,
          waiting: false,
          book: null,
          nodes: [
            {
              ...section,
              pdfPage: 2,
              pdfPageEnd: 20,
              coverage: 'SUMMARIZED',
              summaryLevel: 'CHAPTER',
              words: 10,
              sampled: false,
              chunksGiven: 1,
              chunksTotal: 1,
              supportCount: 0,
              gapReason: null,
            },
          ],
          nodesTruncated: false,
          summarised: 1,
          gaps: 0,
          strayGaps: [],
          unplacedSummaries: 0,
        }),
      ),
      http.get(`/api/books/${sampleBook.id}/summaries/sections/sec-1`, () =>
        HttpResponse.json({
          sectionId: 'sec-1',
          truncated: false,
          items: [
            {
              sectionId: 'sec-1',
              gapReason: null,
              summary: {
                level: 'CHAPTER',
                text: 'Roots are explained here.',
                words: 4,
                model: 'claude-haiku-5-5',
                createdAt: '2026-12-01T10:00:00Z',
                sampled: false,
                chunksGiven: 1,
                chunksTotal: 1,
                supports: [],
              },
            },
          ],
        }),
      ),
    )
    renderAt(readUrl('?page=5'))
    const user = userEvent.setup()

    expect(screen.queryByTestId('reader-summary')).not.toBeInTheDocument()
    await user.click(await screen.findByTestId('reader-summary-toggle'))

    expect(await screen.findByText('Roots are explained here.')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Close summary' }))
    expect(screen.queryByTestId('reader-summary')).not.toBeInTheDocument()
  })
})
