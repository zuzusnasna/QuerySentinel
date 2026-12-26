import { formatCount } from '../format.js'
import { AccessGlyph } from './AccessDiagram.jsx'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'

/** EXPLAIN 표. compareTo를 주면 같은 테이블의 값과 달라진 칸을 강조한다. */
export default function PlanTable({ plan, compareTo, caption }) {
  return (
    <Table className="plan stack">
        <caption>{caption}</caption>
        <TableHeader>
          <TableRow>
            <TableHeaderCell scope="col">테이블</TableHeaderCell>
            <TableHeaderCell scope="col">접근</TableHeaderCell>
            <TableHeaderCell scope="col">사용 인덱스</TableHeaderCell>
            <TableHeaderCell scope="col" className="number">예상 행</TableHeaderCell>
            <TableHeaderCell scope="col">Extra</TableHeaderCell>
          </TableRow>
        </TableHeader>
        <TableBody>
          {plan.map((row, index) => {
            const other = compareTo?.find((each) => each.table === row.table)
            const changed = (field) => (compareTo && other?.[field] !== row[field] ? 'changed' : undefined)
            return (
              <TableRow key={index}>
                <TableCell data-label="테이블">{row.table ?? '-'}</TableCell>
                <TableCell data-label="접근" className="nowrap"><span><AccessGlyph type={row.accessType} /><span className={changed('accessType')}>{row.accessType ?? '-'}</span></span></TableCell>
                <TableCell data-label="사용 인덱스"><span className={changed('key')}>{row.key ?? '없음'}</span></TableCell>
                <TableCell data-label="예상 행" className="number">{formatCount(row.rows)}</TableCell>
                <TableCell data-label="Extra"><span className={changed('extra')}>{row.extra ?? '-'}</span></TableCell>
              </TableRow>
            )
          })}
        </TableBody>
      </Table>
  )
}
