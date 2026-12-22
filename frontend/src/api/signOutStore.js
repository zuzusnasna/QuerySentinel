import { create } from 'zustand'

/** 로그인이 끝났다는 신호와 로그인 화면에 띄울 안내. 세션 정보 자체는 서버 상태라 React Query에만 둔다. */
export const useSignOutStore = create((set) => ({
  count: 0,
  notice: null,
  signOut: (notice = null) => set(({ count }) => ({ count: count + 1, notice })),
  clearNotice: () => set({ notice: null }),
}))
