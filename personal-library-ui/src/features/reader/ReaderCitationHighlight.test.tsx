import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { MemoryRouter, useLocation } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { Citation } from '../../api/client'
import { App } from '../../app/App'
import { readerHandlers, sampleBook } from '../../test/handlers'
import { server } from '../../test/server'
import { citation } from '../conversations/fixtures'

const mocks = vi.hoisted(() => ({ scrolled: vi.fn() }))

vi.mock('./pdfjs', () => {
  // a page displayed 200 x 300 px at 100 %: the viewport reports the displayed size
  const page = {
    getViewport: (options: { scale: number }) => ({ width: 200 * options.scale, height: 300 * options.scale, scale: options.scale }),
    render: () => ({ promise: Promise.resolve(), cancel: () => {} }),
    streamTextContent: () => ({}),
    cleanup: () => {},
  }
  const pdf = {
    numPages: 60,
    getPage: () => Promise.resolve(page),
    getOutline: () => Promise.resolve([]),
    getDestination: () => Promise.resolve(null),
    getPageIndex: () => Promise.reject(new Error('no')),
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
  mocks.scrolled.mockClear()
  Element.prototype.scrollIntoView = function scroll(this: Element) {
    mocks.scrolled(this.getAttribute('data-testid'))
  }
})

function Url() {
  const location = useLocation()
  return <output data-testid="url">{location.pathname + location.search}</output>
}

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={['/', path]} initialIndex={1}>
      <Url />
      <App />
    </MemoryRouter>,
  )
}

const labels = Array.from({ length: 60 }, (_, i) => String(i - 17))
const url = (query: string) => `/books/${sampleBook.id}/read${query}`

const lineOne = { x: 0.1, y: 0.2, width: 0.5, height: 0.05 }
const lineTwo = { x: 0.1, y: 0.26, width: 0.3, height: 0.05 }
const onNext = { x: 0.1, y: 0.1, width: 0.4, height: 0.05 }

function cited(overrides: Partial<Citation> = {}): Citation {
  return citation({
    id: 'c-1',
    bookId: sampleBook.id,
    pdfPage: 41,
    pdfPageEnd: 42,
    printedPage: '23',
    printedPageEnd: '24',
    highlight: {
      status: 'LOCATED',
      textGeneration: 3,
      charStart: 1000,
      charEnd: 1500,
      checkedGeneration: 3,
      partial: false,
      algorithm: 2,
      pages: [
        { page: 41, rects: [lineOne, lineTwo] },
        { page: 42, rects: [onNext] },
      ],
    },
    ...overrides,
  })
}

function serve(c: Citation) {
  server.use(...readerHandlers(sampleBook, labels), http.get(`/api/citations/${c.id}`, () => HttpResponse.json(c)))
}

async function rects() {
  const overlay = await screen.findByTestId('highlight-overlay')
  return within(overlay).getAllByTestId('highlight-rect')
}

describe('a citation opened in the reader', () => {
  it('marks the rectangles of the cited page, scaled to the displayed page, and brings them into view', async () => {
    serve(cited())
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    const marks = await rects()

    expect(marks).toHaveLength(2)
    // the displayed page is 200 x 300 px at 100 % (viewport 200 * scale 4/3 = 266.67 x 400): fractions of that size
    const first = marks[0]!.style
    expect(parseFloat(first.left)).toBeCloseTo(0.1 * (200 * (96 / 72)), 1)
    expect(parseFloat(first.top)).toBeCloseTo(0.2 * (300 * (96 / 72)), 1)
    expect(parseFloat(first.width)).toBeCloseTo(0.5 * (200 * (96 / 72)), 1)
    expect(parseFloat(first.height)).toBeCloseTo(0.05 * (300 * (96 / 72)), 1)
    await waitFor(() => expect(mocks.scrolled).toHaveBeenCalledWith('highlight-rect'))
  })

  it('shows both page numbers in the panel and the pages the passage is marked on', async () => {
    serve(cited())
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    const panel = await screen.findByTestId('reader-citation-panel')

    await waitFor(() => expect(screen.getByTestId('reader-citation-pages')).toHaveTextContent('pp. 23–24 · PDF pp. 41–42'))
    expect(panel).toHaveTextContent('Domain-Driven Design')
    expect(screen.getByTestId('reader-citation-excerpt')).toHaveTextContent('An aggregate is a cluster')
    expect(screen.getByTestId('reader-highlight-marked')).toHaveTextContent('Marked on PDF pages 41, 42')
    await waitFor(() => expect(screen.getByTestId('page-indicator')).toHaveTextContent('p. 23 · PDF 41'))
  })

  it('a passage over a page break is marked on the second page too', async () => {
    serve(cited())
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))
    await rects()
    const user = userEvent.setup()

    await user.click(screen.getByRole('button', { name: 'Go to PDF page 42' }))

    await waitFor(() => expect(screen.getByTestId('url')).toHaveTextContent(url('?page=42&citation=c-1&hl=1000-1500&gen=3')))
    await waitFor(async () => expect(await rects()).toHaveLength(1))
    expect(parseFloat((await rects())[0]!.style.top)).toBeCloseTo(0.1 * (300 * (96 / 72)), 1)
  })

  it('opens the cited page without a mark and says so when the passage could not be located', async () => {
    serve(
      cited({
        highlight: { status: 'NOT_LOCATED', textGeneration: null, charStart: null, charEnd: null, pages: [], checkedGeneration: 5, partial: false, algorithm: 2 },
      }),
    )
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    expect(await screen.findByTestId('reader-highlight-note')).toHaveTextContent('could not be located')
    await waitFor(() => expect(screen.getByTestId('pdf-page')).toHaveAttribute('data-rendered', 'true'))
    expect(screen.queryByTestId('highlight-rect')).not.toBeInTheDocument()
    expect(screen.getByTestId('page-indicator')).toHaveTextContent('PDF 41')
  })

  it('says that the passage was found again in the current text of the book, and where', async () => {
    serve(
      cited({
        highlight: {
          status: 'RELOCATED',
          textGeneration: 9,
          charStart: 10,
          charEnd: 90,
          checkedGeneration: 9,
          partial: false,
          algorithm: 2,
          pages: [{ page: 44, rects: [lineOne] }],
        },
      }),
    )
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    expect(await screen.findByTestId('reader-highlight-marked')).toHaveTextContent('found again')
    expect(screen.getByRole('button', { name: 'Go to PDF page 44' })).toBeInTheDocument()
    expect(screen.queryByTestId('highlight-rect')).not.toBeInTheDocument() // none on page 41
  })

  it('says that the passage is marked only in part when some page could not be matched', async () => {
    const base = cited()
    serve(cited({ highlight: { ...base.highlight!, partial: true } }))
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    expect(await screen.findByTestId('reader-highlight-partial')).toHaveTextContent('Partly marked')
    expect(await rects()).toHaveLength(2)
  })

  it('says why nothing is marked when the PDF could not be read', async () => {
    serve(
      cited({
        highlight: {
          status: 'NOT_LOCATED',
          textGeneration: null,
          charStart: null,
          charEnd: null,
          pages: [],
          checkedGeneration: 5,
          partial: false,
          reason: 'PDF_UNREADABLE',
          algorithm: 2,
        },
      }),
    )
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    expect(await screen.findByTestId('reader-highlight-note')).toHaveTextContent('PDF of this book could not be read')
  })

  it('says so when the citation has no highlight yet instead of staying silent', async () => {
    serve(cited({ highlight: undefined }))
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    expect(await screen.findByTestId('reader-highlight-note')).toHaveTextContent('has not been worked out yet')
    expect(screen.queryByTestId('highlight-rect')).not.toBeInTheDocument()
  })

  it('is a labelled region and tints the layer once, so overlapping rectangles do not darken twice', async () => {
    serve(cited())
    renderAt(url('?page=41&citation=c-1&hl=1000-1500&gen=3'))

    await rects()

    expect(await screen.findByRole('region', { name: 'Cited passage' })).toBeInTheDocument()
    const overlay = screen.getByTestId('highlight-overlay')
    expect(overlay.style.opacity).toBe('0.35')
    for (const rect of within(overlay).getAllByTestId('highlight-rect')) {
      expect(rect.style.opacity).toBe('')
    }
  })

  it('says so when the citation cannot be read', async () => {
    server.use(...readerHandlers(sampleBook, labels), http.get('/api/citations/c-9', () => new HttpResponse(null, { status: 404 })))
    renderAt(url('?page=3&citation=c-9'))

    expect(await screen.findByTestId('reader-citation-error')).toHaveTextContent('could not be read')
  })
})

describe('a passage of the search page opened in the reader', () => {
  it('marks the passage the service locates, without a citation card', async () => {
    server.use(
      ...readerHandlers(sampleBook, labels),
      http.get(`/api/books/${sampleBook.id}/highlight`, ({ request }) => {
        const q = new URL(request.url).searchParams
        expect([q.get('generation'), q.get('start'), q.get('end')]).toEqual(['3', '100', '250'])
        return HttpResponse.json({ status: 'LOCATED', partial: false, pages: [{ page: 7, rects: [lineOne] }] })
      }),
    )
    renderAt(url('?page=7&hl=100-250&gen=3'))

    expect(await rects()).toHaveLength(1)
    expect(screen.getByTestId('reader-highlight-marked')).toHaveTextContent('Marked on PDF page 7')
    expect(screen.queryByTestId('reader-citation-pages')).not.toBeInTheDocument()
  })

  it('says honestly that the text changed when the service cannot find the generation any more', async () => {
    server.use(
      ...readerHandlers(sampleBook, labels),
      http.get(`/api/books/${sampleBook.id}/highlight`, () => HttpResponse.json({ status: 'TEXT_CHANGED', pages: [] })),
    )
    renderAt(url('?page=7&hl=100-250&gen=3'))

    expect(await screen.findByTestId('reader-highlight-note')).toHaveTextContent('extracted again')
    expect(screen.queryByTestId('highlight-rect')).not.toBeInTheDocument()
  })

  it('does nothing about an address without a passage', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(url('?page=7'))

    await screen.findByTestId('page-indicator')
    expect(screen.queryByTestId('reader-citation-panel')).not.toBeInTheDocument()
  })
})
