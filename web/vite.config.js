import { defineConfig } from 'vitest/config'
import react from '@vitejs/plugin-react'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(here, '..')
// В артефакт сайта копируем только то, что реально нужно публичной странице:
// standings.json и аватары. Без data/private, data/v2 и confirmations (десятки МБ).
const staticDirs = []

function copyRecursive(source, destination) {
  if (!fs.existsSync(source)) return
  fs.mkdirSync(destination, { recursive: true })
  for (const entry of fs.readdirSync(source, { withFileTypes: true })) {
    const from = path.join(source, entry.name)
    const to = path.join(destination, entry.name)
    if (entry.isDirectory()) copyRecursive(from, to)
    else if (entry.isFile()) fs.copyFileSync(from, to)
  }
}

function serveRepoData() {
  return {
    name: 'serve-repo-data',
    configureServer(server) {
      server.middlewares.use((req, res, next) => {
        const pathname = decodeURIComponent((req.url || '').split('?')[0])
        const match = pathname.match(/^\/(data|avatars|catalog|confirmations)\/(.+)$/)
        if (!match) return next()
        const file = path.join(repoRoot, match[1], match[2])
        const resolved = path.resolve(file)
        if (!resolved.startsWith(path.join(repoRoot, match[1]) + path.sep) || !fs.existsSync(resolved)) {
          return next()
        }
        res.setHeader('Content-Type', 'application/octet-stream')
        fs.createReadStream(resolved).pipe(res)
      })
    },
    closeBundle() {
      const outDir = path.join(here, 'dist')
      const standings = path.join(repoRoot, 'data', 'standings.json')
      if (fs.existsSync(standings)) {
        fs.mkdirSync(path.join(outDir, 'data'), { recursive: true })
        fs.copyFileSync(standings, path.join(outDir, 'data', 'standings.json'))
      }
      copyRecursive(path.join(repoRoot, 'avatars'), path.join(outDir, 'avatars'))
      const nojekyll = path.join(repoRoot, '.nojekyll')
      if (fs.existsSync(nojekyll)) fs.copyFileSync(nojekyll, path.join(outDir, '.nojekyll'))
    }
  }
}

export default defineConfig({
  base: './',
  plugins: [react(), serveRepoData()],
  build: {
    outDir: 'dist',
    emptyOutDir: true
  },
  test: {
    environment: 'node',
    include: ['src/**/*.test.js']
  }
})
