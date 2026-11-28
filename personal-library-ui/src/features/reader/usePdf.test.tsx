import { renderHook, waitFor } from '@testing-library/react'
import { StrictMode } from 'react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { PDFJS_ASSETS, usePdf } from './usePdf'

const mocks = vi.hoisted(() => ({ getDocument: vi.fn(), destroy: vi.fn() }))

vi.mock('./pdfjs', () => ({ getDocument: mocks.getDocument, TextLayer: class {} }))

beforeEach(() => {
  mocks.getDocument.mockReset()
  mocks.destroy.mockReset().mockResolvedValue(undefined)
  mocks.getDocument.mockImplementation(() => ({
    promise: Promise.resolve({ numPages: 3 }),
    destroy: mocks.destroy,
  }))
})

describe('usePdf', () => {
  it('opens the PDF with ranged loading and the bundled support files', async () => {
    const { result } = renderHook(() => usePdf('/api/books/1/file'))

    await waitFor(() => expect(result.current.status).toBe('ready'))
    expect(mocks.getDocument).toHaveBeenCalledWith(
      expect.objectContaining({ url: '/api/books/1/file', disableAutoFetch: true, disableStream: true, ...PDFJS_ASSETS }),
    )
  })

  it('does not start loading when it unmounts before pdf.js has been imported', async () => {
    const { unmount } = renderHook(() => usePdf('/api/books/1/file'))
    unmount()

    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(mocks.getDocument).not.toHaveBeenCalled()
  })

  it('destroys the loading task on unmount, also while it is still loading', async () => {
    mocks.getDocument.mockImplementation(() => ({ promise: new Promise(() => {}), destroy: mocks.destroy }))
    const { unmount } = renderHook(() => usePdf('/api/books/1/file'))
    await waitFor(() => expect(mocks.getDocument).toHaveBeenCalledTimes(1))

    unmount()
    expect(mocks.destroy).toHaveBeenCalledTimes(1)
  })

  it('leaves exactly one live task under StrictMode double mounting', async () => {
    const { result, unmount } = renderHook(() => usePdf('/api/books/1/file'), { wrapper: StrictMode })

    await waitFor(() => expect(result.current.status).toBe('ready'))
    expect(mocks.getDocument.mock.calls.length - mocks.destroy.mock.calls.length).toBe(1)
    unmount()
    expect(mocks.getDocument.mock.calls.length - mocks.destroy.mock.calls.length).toBe(0)
  })

  it('reports an open failure', async () => {
    mocks.getDocument.mockImplementation(() => ({ promise: Promise.reject(new Error('Invalid PDF')), destroy: mocks.destroy }))
    const { result } = renderHook(() => usePdf('/api/books/1/file'))

    await waitFor(() => expect(result.current).toEqual({ status: 'error', message: 'Invalid PDF' }))
  })
})
