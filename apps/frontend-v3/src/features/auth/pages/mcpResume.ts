// Only a server-generated handle may cross the router boundary. The target stays in the session.
export function mcpHandle() {
  const id = new URLSearchParams(window.location.search).get('mcp')
  return id && /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id) ? id : null
}

export function resumeMcp() {
  const id = mcpHandle()
  if (!id) return false
  window.location.replace(`/mipla2/mcp/resume?id=${id}`)
  return true
}
