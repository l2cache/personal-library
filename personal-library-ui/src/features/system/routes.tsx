import type { Feature } from '../../app/routes'
import { LlmCallDetailPage } from './LlmCallDetailPage'
import { LlmCallList } from './LlmCallList'

export const llmCallsFeature: Feature = {
  routes: [
    { path: 'system/llm-calls', element: <LlmCallList /> },
    { path: 'system/llm-calls/:id', element: <LlmCallDetailPage /> },
  ],
  nav: [{ to: '/system/llm-calls', label: 'Model calls', placement: 'footer' }],
}
