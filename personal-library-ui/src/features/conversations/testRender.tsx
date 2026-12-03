import { MantineProvider } from '@mantine/core'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import type { ReactNode } from 'react'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { theme } from '../../app/theme'

export function Location() {
  const location = useLocation()
  return <span data-testid="location">{location.pathname + location.search}</span>
}

/** Renders the element inside Mantine, TanStack Query and a memory router (optionally with routes, to test navigation). */
export function renderWithProviders(element: ReactNode, url = '/') {
  return render(
    <MantineProvider theme={theme} env="test">
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={[url]}>
          {element}
          <Location />
        </MemoryRouter>
      </QueryClientProvider>
    </MantineProvider>,
  )
}

/** Renders routes (path -> element) at the url. */
export function renderRoutes(routes: Record<string, ReactNode>, url: string) {
  return renderWithProviders(
    <Routes>
      {Object.entries(routes).map(([path, element]) => (
        <Route key={path} path={path} element={element} />
      ))}
    </Routes>,
    url,
  )
}
