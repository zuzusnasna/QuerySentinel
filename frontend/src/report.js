import { formatCount, formatImprovement, formatMs, formatRatio } from './format.js'
import { STATES } from './states.js'
import { RESULTS, suggestionTitle } from './suggestions.js'

const fence = (text) => ['```sql', text, '```']

/** PR 본문이나 이슈에 붙여 넣을 Markdown 리포트. 검증한 수정안만 싣는다. */
export function buildReport(query, comparison, suggestions) {
  const { baseline, current, check, missingIndexes } = comparison
  const lines = [`## ${STATES[check.status].label}: ${query.name}`, '', ...fence(comparison.sql), '']
  check.reasons.forEach((reason) => lines.push(`- ${reason}`))
  missingIndexes.forEach((index) => lines.push(`- 사라진 인덱스: \`${index.name} (${index.columns.join(', ')})\``))
  if (current) {
    lines.push('', '| 항목 | 기준 | 현재 | 변화 |', '|---|---:|---:|---:|',
      `| 실행 시간 | ${formatMs(baseline.execTimeMs)} | ${formatMs(current.execTimeMs)} | ${formatRatio(check.timeRatio)} |`,
      `| 조회 행 수 | ${formatCount(baseline.rowsExamined)} | ${formatCount(current.rowsExamined)} | ${formatRatio(check.rowsRatio)} |`)
  }
  for (const suggestion of suggestions) {
    const { verification } = suggestion
    if (!verification?.after) continue
    lines.push('', `### ${suggestionTitle(suggestion)} (${RESULTS[verification.status].label})`, '')
    if (suggestion.ddl) lines.push(...fence(`${suggestion.ddl};`))
    if (suggestion.rewrittenSql) lines.push(...fence(`${suggestion.rewrittenSql};`))
    lines.push('', `샌드박스 실측: 시간 ${formatMs(verification.before.execTimeMs)} → ${formatMs(verification.after.execTimeMs)} (${formatImprovement(verification.timeImprovementPct)})`
      + (verification.rowsImprovementPct == null ? '' : `, 조회 행 ${formatCount(verification.before.rowsExamined)} → ${formatCount(verification.after.rowsExamined)} (${formatImprovement(verification.rowsImprovementPct)})`))
    verification.report?.findings.forEach((finding) => lines.push(`- ${finding}`))
    if (verification.report?.rollbackDdl) lines.push(`- 되돌리기: \`${verification.report.rollbackDdl}\``)
    const worse = verification.impacts?.filter((impact) => impact.status !== 'OK') ?? []
    if (worse.length) lines.push(`느려진 다른 쿼리: ${worse.map((impact) => impact.name).join(', ')}`)
  }
  return `${lines.join('\n')}\n`
}
