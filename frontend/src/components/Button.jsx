import { Button as AstryxButton } from '@astryxdesign/core/Button'

/** disabled를 주면 누를 수 없는 버튼이 초점도 받지 않게 한다. Astryx의 isDisabled만으로는 aria-disabled가 된다. */
export default function Button({ disabled, ...props }) {
  return <AstryxButton {...props} isDisabled={disabled} disabled={disabled} />
}
