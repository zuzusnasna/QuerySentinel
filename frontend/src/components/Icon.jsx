const PATHS = {
  sun: 'M12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM12 3v1.500M12 19.500V21M3 12h1.500M19.500 12H21M5.600 5.600l1.100 1.100M17.300 17.300l1.100 1.100M18.400 5.600l-1.100 1.100M6.700 17.300l-1.100 1.100',
  moon: 'M19.500 14.500A8 8 0 0 1 9.500 4.500a8 8 0 1 0 10 10z',
  terminal: 'M4 5h16v14H4zM7.500 9.500 10.500 12l-3 2.500M12.500 15H16',
  device: 'M4 5h16v11H4zM9 20h6M12 16v4',
  copy: 'M9 9h11v11H9zM5 15V4h11',
  check: 'M5 12.500l4.500 4.500L19 7.500',
  upload: 'M12 16V5M7.500 9 12 4.500 16.500 9M4 15v4a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-4',
}

/** 장식이다. 뜻은 옆의 글자가 전한다. */
export default function Icon({ name }) {
  return (
    <svg className="icon" viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d={PATHS[name]} /></svg>
  )
}
