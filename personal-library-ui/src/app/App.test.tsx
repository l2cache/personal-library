import { render, screen } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import { server } from '../test/server'
import { App } from './App'

function renderApp(path = '/') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <App />
    </MemoryRouter>,
  )
}

describe('App', () => {
  it('opens into an empty library and shows service information in the footer', async () => {
    renderApp()

    expect(await screen.findByRole('heading', { name: 'No books yet' })).toBeInTheDocument()
    expect(await screen.findByTestId('system-info')).toHaveTextContent('pgvector 0.8.7')
    expect(screen.getByTestId('system-info')).toHaveTextContent('PostgreSQL 18.1')
  })

  it('reports an unavailable service in the footer', async () => {
    server.use(http.get('/api/system/info', () => HttpResponse.json({}, { status: 500 })))
    renderApp()

    expect(await screen.findByText('Service unavailable')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'No books yet' })).toBeInTheDocument()
  })

  it('shows a not-found page for unknown routes', async () => {
    renderApp('/nowhere')

    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument()
  })
})