export async function api(path, method = 'GET', body) {
  const form = body instanceof FormData
  const response = await fetch('/api/' + path, {
    method,
    headers: { 'X-AutoShorts': '1', ...(!form && body ? { 'Content-Type': 'application/json' } : {}) },
    body: form ? body : JSON.stringify(body),
  })
  const result = await response.json().catch(() => null)
  if (!response.ok)
    throw new Error(
      result?.message ||
        (response.status === 413
          ? 'Choose a file under 500 MB.'
          : 'Request failed (' + response.status + '). Check your connection and settings.'),
    )
  return result
}
