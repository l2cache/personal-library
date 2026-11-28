// Fails when src/api/schema.ts differs from what the service's OpenAPI document generates.
import { execFileSync } from 'node:child_process'
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const spec = '../personal-library-service/build/openapi.json'
const committed = 'src/api/schema.ts'

if (!existsSync(spec)) {
  console.error(
    `Missing ${spec}. Generate it first: cd ../personal-library-service; .\\gradlew.bat test --tests "*OpenApiSpecExportTest"`,
  )
  process.exit(1)
}

const dir = mkdtempSync(join(tmpdir(), 'pl-api-check-'))
try {
  const out = join(dir, 'schema.ts')
  execFileSync(process.execPath, ['node_modules/openapi-typescript/bin/cli.js', spec, '-o', out], {
    stdio: 'pipe',
  })
  const normalise = (path) => readFileSync(path, 'utf8').replaceAll('\r\n', '\n')
  if (normalise(out) !== normalise(committed)) {
    console.error(`${committed} is out of date. Run: npm run api:generate`)
    process.exit(1)
  }
  console.log(`${committed} is up to date`)
} finally {
  rmSync(dir, { recursive: true, force: true })
}