import { Link } from 'react-router'

/** Astryx의 링크가 새로 고침 없이 라우터로 이동하게 한다. */
export default function RouterAnchor({ href, ...props }) {
  return <Link {...props} to={href} />
}
