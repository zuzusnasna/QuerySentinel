import { useState } from 'react'
import Icon from './Icon.jsx'

export default function CopyButton({ text, label = '복사', name, className = 'small' }) {
  const [result, setResult] = useState(null)

  async function copy() {
    try {
      await navigator.clipboard.writeText(text)
      setResult('복사됨')
    } catch {
      setResult('복사 실패')
    }
    setTimeout(() => setResult(null), 1500)
  }

  return <button type="button" className={className} onClick={copy} aria-label={result ?? name}><Icon name={result === '복사됨' ? 'check' : 'copy'} />{result ?? label}</button>
}
