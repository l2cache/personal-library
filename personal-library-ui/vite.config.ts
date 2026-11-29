import { readdirSync, readFileSync, statSync } from 'node:fs'
import { join, relative, resolve, sep } from 'node:path'
import react from '@vitejs/plugin-react'
import type { Plugin } from 'vite'
import { defineConfig } from 'vitest/config'

/**
 * Publishes the pdf.js support files under `/pdfjs/` (see `PDFJS_ASSETS` in `usePdf.ts`): CMaps, the standard fonts,
 * the wasm decoders and the ICC profiles. They are emitted into the build output and served by the dev server.
 */
function pdfjsAssets(): Plugin {
  const root = resolve(import.meta.dirname, 'node_modules/pdfjs-dist')
  const folders = ['cmaps', 'standard_fonts', 'wasm', 'iccs']

  function* filesIn(directory: string): Generator<string> {
    for (const name of readdirSync(directory)) {
      const path = join(directory, name)
      if (statSync(path).isDirectory()) yield* filesIn(path)
      else yield path
    }
  }

  return {
    name: 'pdfjs-assets',
    configureServer(server) {
      server.middlewares.use('/pdfjs', (request, response, next) => {
        const path = resolve(root, decodeURIComponent((request.url ?? '').split('?')[0] ?? '').replace(/^\//, ''))
        const inside = folders.some((folder) => path.startsWith(join(root, folder) + sep))
        if (!inside || !statSync(path, { throwIfNoEntry: false })?.isFile()) return next()
        if (path.endsWith('.wasm')) response.setHeader('Content-Type', 'application/wasm')
        response.end(readFileSync(path))
      })
    },
    generateBundle() {
      for (const folder of folders) {
        for (const file of filesIn(join(root, folder))) {
          this.emitFile({
            type: 'asset',
            fileName: `pdfjs/${relative(root, file).split(sep).join('/')}`,
            source: readFileSync(file),
          })
        }
      }
    },
  }
}

export default defineConfig({
  plugins: [react(), pdfjsAssets()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8081',
      '/v3': 'http://localhost:8081',
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    // Every test file runs in its own isolated worker, each with a jsdom of its own. With one worker per logical CPU
    // (23 here) the files starve each other and, with a Gradle build running beside them, a 1.3 s test took over 5 s and timed
    // out; a few workers finish the whole run in the same wall time and every test in about the time it takes alone.
    maxWorkers: 6,
  },
})
