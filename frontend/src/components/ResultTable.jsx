import { formatCount, formatMs } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'

const indexes = ({ plan }) => [...new Set(plan.map((row) => row.key ?? '없음'))].join(', ')

const ROWS = [
  { key: 'rows', label: '조회 행', size: ({ rowsExamined }) => rowsExamined, value: ({ rowsExamined }) => formatCount(rowsExamined) },
  { key: 'time', label: '시간', size: ({ execTimeMs }) => execTimeMs, value: ({ execTimeMs }) => formatMs(execTimeMs) },
  { key: 'index', label: '사용 인덱스', value: indexes },
]

function Meter({ value, most, tone }) {
  if (value == null || !most) return null
  return <span className="meter thin"><i className={tone} style={{ width: `${(value / most) * 100}%` }} /></span>
}

/** 같은 쿼리를 잰 결과를 나란히 놓는다. columns: { label, measurement, tone, changes: { rows, time } } */
export default function ResultTable({ caption, columns }) {
  // MySQL이 일부 행을 세지 않은 측정이 섞이면 조회 행 수를 비교할 수 없다
  const partial = columns.some(({ measurement }) => measurement.rowsPartial)
  const rows = partial ? ROWS.filter(({ key }) => key !== 'rows') : ROWS
  return (
    <>
      <Table className="stack results">
          <caption className="visually-hidden">{caption}</caption>
          <TableHeader>
            <TableRow>
              <TableHeaderCell scope="col">항목</TableHeaderCell>
              {columns.map(({ label }) => <TableHeaderCell key={label} scope="col">{label}</TableHeaderCell>)}
            </TableRow>
          </TableHeader>
          <TableBody>
            {rows.map(({ key, label, size, value }) => (
              <TableRow key={key}>
                <TableHeaderCell scope="row">{label}</TableHeaderCell>
                {columns.map(({ label: column, measurement, tone, changes }) => (
                  <TableCell key={column} data-label={column} className={tone}>
                    {value(measurement)}{changes?.[key] && <> <span className="muted">{changes[key]}</span></>}
                    {size && <Meter value={size(measurement)} most={Math.max(...columns.map((each) => size(each.measurement) ?? 0))} tone={tone} />}
                  </TableCell>
                ))}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      {partial && <p className="muted">조회 행 수는 비교할 수 없습니다. MySQL이 임시 결과를 만들며 읽은 행을 세지 않습니다.</p>}
    </>
  )
}
