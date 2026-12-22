import { formatBytes, formatMs } from '../format.js'

/** 스키마 변경으로 달라진 디스크 사용량과 쓰기 시간 */
export default function StorageCost({ indexSizeBytes, writeBeforeMs, writeAfterMs }) {
  if (indexSizeBytes == null) return null
  return (
    <dl className="facts">
      <div>
        <dt>인덱스 디스크</dt>
        <dd>{indexSizeBytes === 0 ? '변화 없음' : `${formatBytes(Math.abs(indexSizeBytes))} ${indexSizeBytes > 0 ? '늘어남' : '줄어듦'}`}</dd>
      </div>
      <div>
        <dt>1,000행 추가 시간</dt>
        <dd>{writeBeforeMs != null && writeAfterMs != null ? `${formatMs(writeBeforeMs)} → ${formatMs(writeAfterMs)}` : '잴 수 없음'}</dd>
      </div>
    </dl>
  )
}
