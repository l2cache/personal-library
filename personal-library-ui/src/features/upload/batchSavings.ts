/**
 * What batch indexing saves, per vendor: the one place the interface takes these figures from. They are the vendors'
 * published batch discounts on the online price (Anthropic and OpenAI: half; Voyage's public-preview batch API: a third).
 */
export const BATCH_SAVINGS: { vendor: string; text: string }[] = [
  { vendor: 'Anthropic', text: 'about half' },
  { vendor: 'OpenAI', text: 'about half' },
  { vendor: 'Voyage', text: 'about a third' },
]

/** "Anthropic and OpenAI about half, Voyage about a third" */
export function batchSavingsText(): string {
  const groups = new Map<string, string[]>()
  for (const { vendor, text } of BATCH_SAVINGS) groups.set(text, [...(groups.get(text) ?? []), vendor])
  return [...groups.entries()].map(([text, vendors]) => `${vendors.join(' and ')} ${text}`).join(', ')
}
