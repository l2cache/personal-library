import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type UserSettings } from '../../api/client'

const key = ['user-settings']

/** The owner's settings (the language explanations are written in). */
export function useUserSettings() {
  return useQuery({ queryKey: key, queryFn: api.userSettings })
}

export function useUpdateUserSettings() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (settings: UserSettings) => api.updateUserSettings(settings),
    onSuccess: (saved) => queryClient.setQueryData(key, saved),
  })
}
