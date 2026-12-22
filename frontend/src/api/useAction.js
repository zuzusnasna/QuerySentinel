import { useMutation, useQueryClient } from '@tanstack/react-query'

/** 서버 상태를 바꾸는 호출. 끝나면 화면의 데이터를 모두 다시 읽는다. */
export function useAction(action, options) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: action,
    ...options,
    onSettled: () => queryClient.invalidateQueries(),
  })
}
