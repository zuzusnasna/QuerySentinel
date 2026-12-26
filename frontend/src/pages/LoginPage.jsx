import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import { useSignOutStore } from '../api/signOutStore.js'
import { ErrorMessage } from '../components/Feedback.jsx'
import Owl from '../components/Owl.jsx'
import ThemeSwitch from '../components/ThemeSwitch.jsx'
import { TextInput } from '@astryxdesign/core/TextInput'
import { Banner } from '@astryxdesign/core/Banner'
import Button from '../components/Button.jsx'

const SSO_ERRORS = new Map([
  ['pending', '계정이 만들어졌습니다. 관리자가 승인하면 로그인할 수 있습니다.'],
  ['disabled', '중지된 계정입니다. 관리자에게 문의하세요.'],
  ['unavailable', 'SSO 서버에 연결할 수 없습니다. 잠시 뒤 다시 시도하세요.'],
  ['failed', 'SSO 로그인에 실패했습니다. 다시 시도해도 안 되면 관리자에게 문의하세요.'],
])

/** 받침에 맞춰 '로'나 '으로'를 붙인다. 한글로 끝나지 않으면 '(으)로'로 둔다. */
function withParticle(name) {
  const code = name.charCodeAt(name.length - 1) - 0xac00
  if (!(code >= 0 && code < 11172)) return `${name}(으)로`
  return name + ([0, 8].includes(code % 28) ? '로' : '으로')
}

export default function LoginPage({ session: { ssoName } }) {
  const { notice, clearNotice } = useSignOutStore()
  const queryClient = useQueryClient()
  const [params, setParams] = useSearchParams()
  const ssoReason = params.get('sso')
  // 화면 안에서 로그아웃하면 세션 정보에 SSO 이름이 없으므로 다시 묻는다
  const latest = useQuery({ queryKey: ['session', 'sso'], queryFn: api.session, enabled: ssoName === undefined })
  const ssoLabel = ssoName ?? latest.data?.ssoName
  const [form, setForm] = useState({ username: '', password: '' })
  const login = useMutation({
    mutationFn: async (values) => {
      await api.login(values)
      return api.session()
    },
    onSuccess: (session) => {
      // 지난 SSO 실패 안내가 다음 로그아웃 때 다시 보이지 않게 지운다
      if (ssoReason !== null) setParams({}, { replace: true })
      clearNotice()
      queryClient.setQueryData(['session'], session)
    },
  })
  const change = (name) => (value) => setForm({ ...form, [name]: value })

  function submit(event) {
    event.preventDefault()
    login.mutate(form)
  }

  return (
    <div className="login">
      <div className="login-art">
        <div className="login-hello">
          <Owl kind="fail" size={96} />
          <p>200,000행을 읽고 10행을 쓰는 쿼리를 찾아냅니다</p>
        </div>
        {/* 무엇을 해 주는 도구인지 보이는 예시. 실제 데이터가 아니라고 함께 적는다 */}
        <figure className="demo">
          <figcaption>점검 결과 예시</figcaption>
          <pre>
            <b>querysentinel $ check</b>{'\n'}
            <span className="fail">실패</span> 회원별 최근 주문  <span className="fail">0.2 → 61 ms</span>{'\n'}
            <span className="muted">     orders 전체 읽기, 200,000행 읽고 10행 사용</span>{'\n\n'}
            <b>$ fix</b>{'\n'}
            <span className="ok">+ CREATE INDEX idx_orders_user{'\n'}+   ON orders (user_id, created_at);</span>
          </pre>
        </figure>
      </div>
      <main>
      <p className="prompt" aria-hidden="true">querysentinel $ login</p>
      <h1 className="brand">QuerySentinel</h1>
      {notice && <p role="status">{notice}</p>}
      {ssoReason !== null && (
        <Banner status={ssoReason === 'pending' ? 'warning' : 'error'} role="alert" title={SSO_ERRORS.get(ssoReason) ?? SSO_ERRORS.get('failed')} />
      )}
      <form className="form" onSubmit={submit}>
        <TextInput label="아이디" htmlName="username" value={form.username} onChange={change('username')} autoComplete="username"
          autoCapitalize="none" spellCheck={false} required hasAutoFocus />
        <TextInput label="비밀번호" type="password" htmlName="password" value={form.password} onChange={change('password')}
          autoComplete="current-password" required />
        <Button type="submit" variant="primary" disabled={login.isPending} label={login.isPending ? '로그인 중' : '로그인'} />
        <ErrorMessage error={login.error} />
        <p className="muted">계정이 없거나 비밀번호를 잊었으면 관리자에게 요청하세요.</p>
      </form>
      {ssoLabel && <Button href="/api/sso" label={`${withParticle(ssoLabel)} 로그인`} />}
      <ThemeSwitch />
      </main>
    </div>
  )
}
