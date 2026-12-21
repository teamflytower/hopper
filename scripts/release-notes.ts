/**
 * Prints Markdown release notes for a Hopper release from the changesets added since the
 * previous hopper-v* tag (.changeset/*.md, see scripts/changeset.ts), grouped by type, with
 * the loader in bold. Internal notes are left out.
 *
 *   bun scripts/release-notes.ts hopper-v0.6.0 [previous-tag]
 *
 * Prints nothing when the range has no changesets to list, so the Release workflow can fall
 * back on GitHub's generated notes.
 */
import { $ } from 'bun'
import { changesetsBetween, pullRequestFor, type ChangeType } from './changeset'

const REPO = 'https://github.com/teamflytower/hopper'
const [to = 'HEAD', fromArg] = process.argv.slice(2)

const previous =
  fromArg ??
  (
    await $`git describe --tags --abbrev=0 --match ${'hopper-v*'} ${`${to}^`}`
      .nothrow()
      .quiet()
      .text()
  ).trim()

const changesets = await changesetsBetween(previous, to)
for (const c of changesets) c.pr = await pullRequestFor(c.path, to)

const sections: [string, ChangeType][] = [
  ['Breaking changes', 'breaking'],
  ['Features', 'feature'],
  ['Fixes', 'fix'],
  ['Performance', 'performance'],
]
const link = (kind: 'issues' | 'pull', n: number) => `[#${n}](${REPO}/${kind}/${n})`
const out: string[] = []
for (const [title, type] of sections) {
  const notes = changesets.filter((c) => c.type === type)
  if (!notes.length) continue
  out.push(`### ${title}`, '')
  for (const n of notes) {
    const refs = [
      ...n.issues.map((i) => link('issues', i)),
      ...(n.pr && !n.issues.includes(n.pr) ? [link('pull', n.pr)] : []),
    ].join(', ')
    out.push(`- **${n.area}:** ${n.text}${refs ? ` (${refs})` : ''}`)
  }
  out.push('')
}
if (out.length) {
  if (previous) out.push(`**Full diff:** ${REPO}/compare/${previous}...${to}`)
  console.log(out.join('\n'))
}
