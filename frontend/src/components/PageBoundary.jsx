import { Banner } from '@astryxdesign/core/Banner'
import { Component } from 'react'
import Button from './Button.jsx'

/** 화면 조각을 받지 못했거나 그리다 실패했을 때, 빈 화면 대신 새로고침을 안내한다. */
export default class PageBoundary extends Component {
  state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  render() {
    if (!this.state.failed) return this.props.children
    return (
      <Banner status="error" role="alert" title="화면을 열지 못했습니다. 새 버전이 배포됐거나 연결이 끊겼을 수 있으니 새로고침하세요."
        endContent={<Button label="새로고침" onClick={() => window.location.reload()} />} />
    )
  }
}
