import { api } from './client.js'

/** 등록하고 바로 기준을 잰다. 기준만 못 재면 쿼리는 남으므로 던지지 않고 { query, error }로 알린다. */
export async function registerWithBaseline(draft) {
  const query = await api.register(draft)
  try {
    await api.baseline(query.id)
    return { query }
  } catch (error) {
    return { query, error: new Error(`등록했지만 기준을 측정하지 못했습니다. ${error.message}`, { cause: error }) }
  }
}
