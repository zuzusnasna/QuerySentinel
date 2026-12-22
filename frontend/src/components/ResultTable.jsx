import { formatCount, formatMs } from '../format.js'

const indexes = ({ plan }) => [...new Set(plan.map((row) => row.key ?? '없음'))].join(', ')

const ROWS = [
  { key: 'rows', label: '조회 행', value: ({ rowsExamined }) => formatCount(rowsExamined) },
  { key: 'time', label: '시간', value: ({ execTimeMs }) => formatMs(execTimeMs) },
  { key: 'index', label: '사용 인덱스', value: indexes },
]

/** 같은 쿼리를 잰 결과를 나란히 놓는다. columns: { label, measurement, tone, changes: { rows, time } } */
export default function ResultTable({ caption, columns }) {
  // MySQL이 일부 행을 세지 않은 측정이 섞이면 조회 행 수를 비교할 수 없다
  const partial = columns.some(({ measurement }) => measurement.rowsPartial)
  const rows = partial ? ROWS.filter(({ key }) => key !== 'rows') : ROWS
  return (
    <>
      <div className="table-scroll">
        <table className="stack results">
          <caption className="visually-hidden">{caption}</caption>
          <thead>
            <tr>
              <th scope="col">항목</th>
              {columns.map(({ label }) => <th key={label} scope="col">{label}</th>)}
            </tr>
          </thead>
          <tbody>
            {rows.map(({ key, label, value }) => (
              <tr key={key}>
                <th scope="row">{label}</th>
                {columns.map(({ label: column, measurement, tone, changes }) => (
                  <td key={column} data-label={column} className={tone}>
                    {value(measurement)}{changes?.[key] && <> <span className="muted">{changes[key]}</span></>}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {partial && <p className="muted">조회 행 수는 비교할 수 없습니다. MySQL이 임시 결과를 만들며 읽은 행을 세지 않습니다.</p>}
    </>
  )
}
