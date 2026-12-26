// 고른 화면 모드를 첫 그림이 나오기 전에 적용한다. 고르지 않았으면 기기 설정을 따른다
try {
  const theme = localStorage.getItem('theme')
  if (theme === 'light' || theme === 'dark') document.documentElement.dataset.theme = theme
  if (theme === 'green') Object.assign(document.documentElement.dataset, { theme: 'dark', palette: 'green' })
} catch { /* 저장소를 쓸 수 없으면 기기 설정을 따른다 */ }
