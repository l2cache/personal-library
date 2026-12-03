import { MantineProvider } from '@mantine/core'
import { theme } from './theme'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { useState } from 'react'
import { useRoutes } from 'react-router'
import { NotFoundPage } from './NotFoundPage'
import { featureRoutes } from './routes'
import { Shell } from './Shell'

function AppRoutes() {
  return useRoutes([{ element: <Shell />, children: [...featureRoutes, { path: '*', element: <NotFoundPage /> }] }])
}

/** Providers and routes. The router itself is supplied by the caller (BrowserRouter, or MemoryRouter in tests). */
export function App() {
  const [queryClient] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }))

  return (
    <MantineProvider theme={theme} defaultColorScheme="auto">
      <QueryClientProvider client={queryClient}>
        <AppRoutes />
      </QueryClientProvider>
    </MantineProvider>
  )
}
