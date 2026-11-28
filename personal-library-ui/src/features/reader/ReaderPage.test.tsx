import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { App } from '../../app/App'
import { readerHandlers, sampleBook } from '../../test/handlers'
import { server } from '../../test/server'

const getPage = vi.hoisted(() => vi.fn())

vi.mock('./pdfjs', () => {
  const page = {
    getViewport: ({ scale }: { scale: number }) => ({ width: 100 * scale, height: 140 * scale, rotation: 0, scale }),
    render: () => ({ promise: Promise.resolve(), cancel: () => {} }),
    streamTextContent: () => ({}),
  }
  const pdf = {
    numPages: 20,
    getPage: (n: number) => {
      getPage(n)
      return Promise.resolve(page)
    },
    getOutline: () => Promise.resolve([{ title: 'Chapter 1', dest: [3], items: [] }]),
    getDestination: () => Promise.resolve(null),
    getPageIndex: () => Promise.resolve(0),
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

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <App />
    </MemoryRouter>,
  )
}

const labels = Array.from({ length: 20 }, (_, i) => (i < 4 ? ['i', 'ii', 'iii', 'iv'][i]! : String(i - 3)))

describe('reader deep link', () => {
  it('opens the page given by ?page= and shows both page numbers', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(`/books/${sampleBook.id}/read?page=7`)

    await screen.findByTestId('page-indicator')
    await waitFor(() => expect(screen.getByTestId('page-indicator')).toHaveTextContent('p. 3 · PDF 7'))
    expect(getPage).toHaveBeenLastCalledWith(7)
    expect(screen.getByTestId('pdf-page')).toHaveAttribute('data-page-number', '7')
  })

  it('falls back to page 1 for an invalid page and moves with Next', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(`/books/${sampleBook.id}/read?page=999`)

    await screen.findByTestId('page-indicator')
    await waitFor(() => expect(screen.getByTestId('page-indicator')).toHaveTextContent('p. i · PDF 1'))
    await userEvent.setup().click(screen.getByRole('button', { name: 'Next' }))
    expect(await screen.findByTestId('page-indicator')).toHaveTextContent('p. ii · PDF 2')
  })

  it('follows an outline entry to its page and offers a download link', async () => {
    server.use(...readerHandlers(sampleBook, labels))
    renderAt(`/books/${sampleBook.id}/read`)

    await userEvent.setup().click(await screen.findByText('Chapter 1'))
    expect(await screen.findByTestId('page-indicator')).toHaveTextContent('PDF 4')
    expect(screen.getByRole('link', { name: 'Download' })).toHaveAttribute(
      'href',
      `/api/books/${sampleBook.id}/file?download=true`,
    )
  })
})
