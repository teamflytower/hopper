import { describe, expect, it } from 'bun:test'
import { $ } from 'bun'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import {
  checkPullRequest,
  fileName,
  formatChangeset,
  isChangeset,
  nextVersion,
  worthReleasing,
  parseChangeset,
} from './changeset'

const note = (front: string, body = 'Joins arrive sooner.') => `---\n${front}\n---\n${body}\n`

describe('changeset notes', () => {
  it('reads type, area, issues and the text on one line', () => {
    const c = parseChangeset(
      '.changeset/a.md',
      note('type: feature\narea: core\nissue: 279, #281', 'A lost reply loses\nnothing.'),
    )
    expect(c).toEqual({
      path: '.changeset/a.md',
      type: 'feature',
      area: 'core',
      issues: [279, 281],
      text: 'A lost reply loses nothing.',
    })
  })

  it('says what to fix', () => {
    expect(() => parseChangeset('x.md', 'no front matter')).toThrow('start with a --- block')
    expect(() => parseChangeset('x.md', note('type: feat\narea: core'))).toThrow('type must be')
    expect(() => parseChangeset('x.md', note('type: fix\narea: kitchen'))).toThrow('area must be')
    expect(() => parseChangeset('x.md', note('type: fix\narea: core\nissue: soon'))).toThrow(
      "isn't a number",
    )
    expect(() => parseChangeset('x.md', note('type: fix\narea: core\nscope: x'))).toThrow(
      'unknown key',
    )
    expect(() => parseChangeset('x.md', note('type: fix\narea: core', ' '))).toThrow(
      'write a sentence',
    )
  })

  it('writes what it reads', () => {
    const c = { type: 'fix' as const, area: 'fabric', issues: [12], text: 'Leaves count again.' }
    expect(parseChangeset('.changeset/b.md', formatChangeset(c))).toMatchObject(c)
  })

  it('names files from the issue and first words, without clashing', () => {
    const c = { issues: [279], text: 'A lost reply loses **nothing** at all.' }
    expect(fileName(c, () => false)).toBe('279-a-lost-reply-loses-nothing.md')
    const taken = new Set(['279-a-lost-reply-loses-nothing.md'])
    expect(fileName(c, (n) => taken.has(n))).toBe('279-a-lost-reply-loses-nothing-2.md')
  })

  it('knows notes from the README and other folders', () => {
    expect(isChangeset('.changeset/a.md')).toBe(true)
    expect(isChangeset('.changeset/README.md')).toBe(false)
    expect(isChangeset('.changeset/old/a.md')).toBe(false)
    expect(isChangeset('docs/a.md')).toBe(false)
  })
})

describe('the pull request check', () => {
  const code = { path: 'core/src/main/java/X.java', source: null }
  const good = { path: '.changeset/a.md', source: note('type: fix\narea: core') }

  it('passes with a valid note', () => {
    expect(checkPullRequest([code, good], false).ok).toBe(true)
  })

  it('fails product changes without one, unless labelled', () => {
    expect(checkPullRequest([code], false).ok).toBe(false)
    expect(checkPullRequest([code], true).ok).toBe(true)
  })

  it('fails a broken note even when labelled', () => {
    const bad = { path: '.changeset/b.md', source: note('type: nope\narea: core') }
    const r = checkPullRequest([code, bad], true)
    expect(r.ok).toBe(false)
    expect(r.messages[0]).toContain('.changeset/b.md')
  })

  it('needs nothing for docs, tests, scripts or workflows', () => {
    const paths = [
      'README.md',
      '.github/workflows/ci.yml',
      'scripts/x.ts',
      'core/src/test/java/ATest.java',
    ]
    expect(
      checkPullRequest(
        paths.map((path) => ({ path, source: null })),
        false,
      ).ok,
    ).toBe(true)
  })
})

describe('the next version', () => {
  const dec = new Date('2026-12-21T12:00:00Z')

  it("counts this month's releases from 1", () => {
    expect(nextVersion(['hopper-v0.6.0'], dec)).toBe('2026.12.1')
    expect(nextVersion(['hopper-v2026.12.1', 'hopper-v2026.12.2', 'hopper-v2026.11.5'], dec)).toBe(
      '2026.12.3',
    )
    expect(nextVersion(['hopper-v2026.12.9', 'hopper-v2026.12.10'], dec)).toBe('2026.12.11')
  })

  it('starts again in a new month, by UTC', () => {
    expect(nextVersion(['hopper-v2026.12.4'], new Date('2026-12-31T23:30:00-02:00'))).toBe(
      '2027.1.1',
    )
  })

  it('releases only when something other than internal notes changed', () => {
    expect(worthReleasing([])).toBe(false)
    expect(worthReleasing(['internal'])).toBe(false)
    expect(worthReleasing(['internal', 'fix'])).toBe(true)
  })
})

describe('release notes from changesets', () => {
  it('lists the changesets since the last tag, and nothing when there are none', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'changesets-'))
    const script = join(import.meta.dir, 'release-notes.ts')
    const git = (...args: string[]) => $`git ${args}`.cwd(dir).quiet()
    const commit = async (message: string, files: Record<string, string>) => {
      for (const [path, text] of Object.entries(files)) await Bun.write(join(dir, path), text)
      await git('add', '-A')
      await git('-c', 'user.name=T', '-c', 'user.email=t@example.com', 'commit', '-qm', message)
    }

    await git('init', '-q', '-b', 'main')
    await commit('feat: first', { 'a.txt': '1' })
    await git('tag', 'hopper-v0.1.0')
    await commit('feat: no note', { 'b.txt': '1' })
    await git('tag', 'hopper-v0.2.0')
    expect((await $`bun ${script} hopper-v0.2.0`.cwd(dir).quiet().text()).trim()).toBe('')

    await commit('feat: with notes', {
      '.changeset/12-jumps.md': note('type: feature\narea: fabric\nissue: 12', 'Counts jumps.'),
      '.changeset/tidy.md': note('type: internal\narea: core', 'Tidied.'),
    })
    await git('tag', 'hopper-v0.3.0')
    const notes = await $`bun ${script} hopper-v0.3.0`.cwd(dir).quiet().text()
    expect(notes).toContain('### Features')
    expect(notes).toContain('- **fabric:** Counts jumps. ([#12](')
    expect(notes).not.toContain('Tidied.')
    expect(notes).toContain('compare/hopper-v0.2.0...hopper-v0.3.0')
  })
})
