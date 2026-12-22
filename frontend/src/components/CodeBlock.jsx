import { useState } from 'react'

export default function CodeBlock({ label, code }) {
  const [result, setResult] = useState('복사')

  async function copy() {
    try {
      await navigator.clipboard.writeText(code)
      setResult('복사됨')
    } catch {
      setResult('복사 실패')
    }
    setTimeout(() => setResult('복사'), 1500)
  }

  return (
    <div className="code-block">
      <div className="code-head">
        <span>{label}</span>
        <button type="button" className="small" onClick={copy} aria-label={`${label} 복사`}>{result}</button>
      </div>
      <pre>{code}</pre>
    </div>
  )
}
