// 고른 화면 모드를 첫 그림이 나오기 전에 적용한다. 고르지 않았으면 기기 설정을 따른다
try {
  // 고른 적이 없으면 어두운 터미널 화면으로 연다
  const theme = localStorage.getItem('theme') ?? 'dark'
  if (theme === 'light' || theme === 'dark') document.documentElement.dataset.theme = theme
} catch { /* 저장소를 쓸 수 없으면 기기 설정을 따른다 */ }
