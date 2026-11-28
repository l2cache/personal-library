import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { useState } from 'react'
import { Route, Routes } from 'react-router'
import { LibraryPage } from '../features/library/LibraryPage'
import { ReaderPage } from '../features/reader/ReaderPage'
import { NotFoundPage } from './NotFoundPage'
import { Shell } from './Shell'

/** Providers and routes. The router itself is supplied by the caller (BrowserRouter, or MemoryRouter in tests). */
export function App() {
  const [queryClient] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }))

  return (
    <MantineProvider defaultColorScheme="auto">
      <QueryClientProvider client={queryClient}>
        <Routes>
          <Route element={<Shell />}>
            <Route index element={<LibraryPage />} />
            <Route path="books/:bookId/read" element={<ReaderPage />} />
            <Route path="*" element={<NotFoundPage />} />
          </Route>
        </Routes>
      </QueryClientProvider>
    </MantineProvider>
  )
}